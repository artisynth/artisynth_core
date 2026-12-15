/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import java.util.*;

import maspack.matrix.*;
import maspack.geometry.*;

/**
 * Exact orientation and segment-triangle predicates for {@link CSGKernel},
 * evaluated for a single, consistent symbolic perturbation of the vertices
 * of two meshes, so that no degenerate configuration exists.
 *
 * <p>Points are identified by global ids: vertex i of mesh0 has id i, vertex
 * j of mesh1 has id n0 + j, and ids {@code >= n0 + n1} denote auxiliary
 * points (such as the far end of a ray). The perturbed position of a point
 * with id k and position p is
 * <pre>
 *    p + eps e_k + delta_k
 * </pre>
 * where {@code e_k} is a given direction for vertices of mesh0 (typically the
 * vertex normal scaled by a sign that depends on the CSG operation, so that
 * mesh0 is slightly grown or shrunk) and zero otherwise, and {@code delta_k}
 * is the "Simulation of Simplicity" perturbation of Edelsbrunner and Muecke,
 * keyed by id, with every delta term infinitely smaller than any power of
 * eps. An orientation sign is therefore the sign of the first nonzero
 * coefficient of the perturbed determinant, ordered first by the SoS order
 * of the delta monomials and then by increasing power of eps.
 *
 * <p>Signs are first computed with a floating point filter; only if this
 * fails is the determinant evaluated exactly, using floating point expansion
 * arithmetic (Shewchuk). The exact evaluation assumes that no intermediate
 * product overflows or underflows.
 */
class CSGPredicates {

   private int myNumVtxs0;
   private double[] myDirs; // 3 per mesh0 vertex, or null

   // counters
   int numFilterFails;  // orient3d calls needing exact evaluation
   int numDegenerate;   // exact calls whose unperturbed determinant was 0
   int numBadDirs;      // eps directions not in front of all incident faces
   // how filter failures were resolved:
   int numExactDiff;    // exact unperturbed sign from exact differences
   int numFilteredD1;   // filtered first order eps term
   int numFullExpansion; // full perturbed expansion
   int numSoS;          // exact calls decided by a delta term

   // ------------------------------------------------------------------
   // SoS order
   // ------------------------------------------------------------------

   /*
    * A delta monomial is a set S of (row, column) pairs, with distinct rows
    * (0-3, in increasing id order) and distinct columns (0-2 for x, y, z).
    * The perturbation of coordinate c of the point with rank r is eps^(2^key)
    * with key = 3*r + (2-c), so the monomial order is the order of the
    * bitmask sum of 2^key, smallest (largest monomial) first.
    */
   private static int[][] mySoSRows; // per monomial: row of each element
   private static int[][] mySoSCols; // per monomial: column of each element

   static {
      ArrayList<int[]> sets = new ArrayList<>(); // {mask, rows..., cols...}
      enumerateSets (sets, new int[3], new int[3], 0, 0, 0, 0);
      Collections.sort (sets, new Comparator<int[]>() {
         public int compare (int[] a, int[] b) {
            return Integer.compare (a[0], b[0]);
         }
      });
      mySoSRows = new int[sets.size()][];
      mySoSCols = new int[sets.size()][];
      for (int i=0; i<sets.size(); i++) {
         int[] s = sets.get(i);
         int n = (s.length-1)/2;
         mySoSRows[i] = Arrays.copyOfRange (s, 1, 1+n);
         mySoSCols[i] = Arrays.copyOfRange (s, 1+n, 1+2*n);
      }
   }

   private static void enumerateSets (
      ArrayList<int[]> sets, int[] rows, int[] cols, int n, int firstRow,
      int usedCols, int mask) {
      int[] s = new int[1+2*n];
      s[0] = mask;
      for (int i=0; i<n; i++) {
         s[1+i] = rows[i];
         s[1+n+i] = cols[i];
      }
      sets.add (s);
      if (n == 3) {
         return;
      }
      for (int r=firstRow; r<4; r++) {
         for (int c=0; c<3; c++) {
            if ((usedCols & (1<<c)) == 0) {
               rows[n] = r;
               cols[n] = c;
               enumerateSets (
                  sets, rows, cols, n+1, r+1, usedCols | (1<<c),
                  mask | (1 << (3*r + 2-c)));
            }
         }
      }
   }

   // permutations of 0..3 and their signs, for Leibniz determinants
   private static final int[][] PERMS = new int[24][];
   private static final int[] PERM_SIGNS = new int[24];

   static {
      int k = 0;
      for (int a=0; a<4; a++) {
         for (int b=0; b<4; b++) {
            for (int c=0; c<4; c++) {
               for (int d=0; d<4; d++) {
                  if (a!=b && a!=c && a!=d && b!=c && b!=d && c!=d) {
                     int[] p = new int[] {a, b, c, d};
                     int inv = 0;
                     for (int i=0; i<4; i++) {
                        for (int j=i+1; j<4; j++) {
                           if (p[i] > p[j]) {
                              inv++;
                           }
                        }
                     }
                     PERMS[k] = p;
                     PERM_SIGNS[k] = (inv%2 == 0 ? 1 : -1);
                     k++;
                  }
               }
            }
         }
      }
   }

   // ------------------------------------------------------------------
   // Construction
   // ------------------------------------------------------------------

   /**
    * Creates predicates for two meshes.
    *
    * @param numVtxs0 number of vertices of mesh0
    * @param dirs0 eps directions for the vertices of mesh0, 3 per vertex,
    * or {@code null} for no eps perturbation (pure SoS)
    */
   CSGPredicates (int numVtxs0, double[] dirs0) {
      myNumVtxs0 = numVtxs0;
      myDirs = dirs0;
   }

   /**
    * Creates predicates whose eps directions for mesh0 are its
    * angle-weighted unit vertex normals times {@code scale}, computed on
    * demand (only vertices involved in degenerate configurations need
    * them).
    *
    * @param mesh0 mesh0, for vertex adjacency
    * @param pos0 positions of the vertices of mesh0 (world coordinates)
    * @param scale scale factor for the normals (the sign of the offset)
    */
   CSGPredicates (PolygonalMesh mesh0, Point3d[] pos0, double scale) {
      if (pos0.length != mesh0.numVertices()) {
         throw new IllegalArgumentException (
            "pos0 has length "+pos0.length+"; mesh0 has "+
            mesh0.numVertices()+" vertices");
      }
      myNumVtxs0 = pos0.length;
      myMesh0 = mesh0;
      myPos0 = pos0;
      myScale = scale;
      myDirs = new double[3*pos0.length];
      myDirState = new byte[pos0.length];
   }

   private PolygonalMesh myMesh0;
   private Point3d[] myPos0;
   private double myScale;
   private byte[] myDirState; // 0: not computed, 1: nonzero, 2: zero

   private boolean hasDir (int id) {
      if (myDirs == null || id >= myNumVtxs0) {
         return false;
      }
      if (myDirState != null) {
         if (myDirState[id] == 0) {
            computeDir (id);
         }
         return myDirState[id] == 1;
      }
      return (myDirs[3*id] != 0 || myDirs[3*id+1] != 0 || myDirs[3*id+2] != 0);
   }

   /**
    * Computes the eps direction of mesh0 vertex v: its angle-weighted
    * unit normal times the scale, or zero if this vanishes. The direction
    * should point to the front of every incident face, so that offsetting
    * the vertex moves each face wholly to one side; if the angle-weighted
    * normal does not, the sum of the unit face normals is tried, then the
    * direction maximizing the minimum angle to the faces' planes (see
    * {@link #maxMarginDir}); if none does (no such direction exists, as
    * at a saddle with folded faces), the angle-weighted normal is kept and
    * {@link #numBadDirs} is incremented. StrictMath is used so that the
    * directions, and hence the perturbation, are reproducible.
    */
   private void computeDir (int v) {
      double nx = 0, ny = 0, nz = 0; // angle-weighted
      double mx = 0, my = 0, mz = 0; // unweighted unit normals
      int nf = 0;
      Point3d pv = myPos0[v];
      Iterator<HalfEdge> it =
         myMesh0.getVertex(v).getIncidentHalfEdges();
      while (it.hasNext()) {
         HalfEdge he = it.next(); // head is v
         if (he.getFace() == null) {
            continue;
         }
         Point3d pa = myPos0[he.getTail().getIndex()];
         Point3d pb = myPos0[he.getNext().getHead().getIndex()];
         // vectors from v to its successor (pb) and predecessor (pa)
         double ux = pb.x-pv.x, uy = pb.y-pv.y, uz = pb.z-pv.z;
         double wx = pa.x-pv.x, wy = pa.y-pv.y, wz = pa.z-pv.z;
         double cx = uy*wz-uz*wy, cy = uz*wx-ux*wz, cz = ux*wy-uy*wx;
         double cmag = StrictMath.sqrt (cx*cx + cy*cy + cz*cz);
         if (cmag == 0) {
            continue;
         }
         double ang = StrictMath.atan2 (cmag, ux*wx + uy*wy + uz*wz);
         double s = ang/cmag;
         nx += s*cx;
         ny += s*cy;
         nz += s*cz;
         mx += cx/cmag;
         my += cy/cmag;
         mz += cz/cmag;
         if (3*nf+3 > myFaceNrms.length) {
            myFaceNrms = Arrays.copyOf (myFaceNrms, 2*myFaceNrms.length);
         }
         myFaceNrms[3*nf] = cx;
         myFaceNrms[3*nf+1] = cy;
         myFaceNrms[3*nf+2] = cz;
         nf++;
      }
      if (!frontOfAllFaces (nx, ny, nz, nf)) {
         if (frontOfAllFaces (mx, my, mz, nf)) {
            nx = mx;
            ny = my;
            nz = mz;
         }
         else if (maxMarginDir (nf) &&
                  frontOfAllFaces (myMinPnt[0], myMinPnt[1], myMinPnt[2], nf)) {
            nx = myMinPnt[0];
            ny = myMinPnt[1];
            nz = myMinPnt[2];
         }
         else {
            numBadDirs++;
         }
      }
      double mag = StrictMath.sqrt (nx*nx + ny*ny + nz*nz);
      int o = 3*v;
      if (mag > 0) {
         myDirs[o] = myScale*nx/mag;
         myDirs[o+1] = myScale*ny/mag;
         myDirs[o+2] = myScale*nz/mag;
         myDirState[v] = 1;
      }
      else {
         myDirState[v] = 2;
      }
   }

   /**
    * True if (dx, dy, dz) has a positive dot product with each of the
    * first nf normals in myFaceNrms.
    */
   private boolean frontOfAllFaces (double dx, double dy, double dz, int nf) {
      for (int i=0; i<nf; i++) {
         double[] n = myFaceNrms;
         if (dx*n[3*i] + dy*n[3*i+1] + dz*n[3*i+2] <= 0) {
            return false;
         }
      }
      return true;
   }

   /**
    * Computes the point of minimum norm in the convex hull of the unit
    * normals of the first nf faces in myFaceNrms, and stores it in
    * myMinPnt. If it is nonzero, it is the direction d that maximizes the
    * minimum over the faces of n_f.d/|d|. The minimum is attained at a
    * vertex, or at the projection of the origin onto an edge or triangle
    * of the points, so these are enumerated (nf is small, and this is
    * called only when the other candidates fail). If the hull contains
    * the origin, no direction is in front of all faces; the enumeration
    * does not detect this (with the origin strictly inside, it returns
    * the nearest boundary point), so the caller must check the result.
    * Returns false if the point is zero (to round-off).
    */
   private boolean maxMarginDir (int nf) {
      if (myUnitNrms.length < 3*nf) {
         myUnitNrms = new double[3*nf];
      }
      double[] u = myUnitNrms;
      for (int i=0; i<nf; i++) {
         double x = myFaceNrms[3*i], y = myFaceNrms[3*i+1], z = myFaceNrms[3*i+2];
         double m = StrictMath.sqrt (x*x + y*y + z*z);
         u[3*i] = x/m;
         u[3*i+1] = y/m;
         u[3*i+2] = z/m;
      }
      double best = Double.POSITIVE_INFINITY;
      double[] p = myMinPnt;
      for (int i=0; i<nf; i++) {
         double ax = u[3*i], ay = u[3*i+1], az = u[3*i+2];
         // vertex i
         double n2 = ax*ax + ay*ay + az*az;
         if (n2 < best) {
            best = n2;
            p[0] = ax; p[1] = ay; p[2] = az;
         }
         for (int j=i+1; j<nf; j++) {
            double ex = u[3*j]-ax, ey = u[3*j+1]-ay, ez = u[3*j+2]-az;
            double ee = ex*ex + ey*ey + ez*ez;
            if (ee > 0) {
               // projection onto edge (i, j)
               double t = -(ax*ex + ay*ey + az*ez)/ee;
               if (t > 0 && t < 1) {
                  double qx = ax+t*ex, qy = ay+t*ey, qz = az+t*ez;
                  n2 = qx*qx + qy*qy + qz*qz;
                  if (n2 < best) {
                     best = n2;
                     p[0] = qx; p[1] = qy; p[2] = qz;
                  }
               }
            }
            for (int k=j+1; k<nf; k++) {
               // projection onto triangle (i, j, k): q = a + s e + t f
               double fx = u[3*k]-ax, fy = u[3*k+1]-ay, fz = u[3*k+2]-az;
               double ef = ex*fx + ey*fy + ez*fz;
               double ff = fx*fx + fy*fy + fz*fz;
               double ae = ax*ex + ay*ey + az*ez;
               double af = ax*fx + ay*fy + az*fz;
               double det = ee*ff - ef*ef;
               if (det <= 0) {
                  continue;
               }
               double ss = (-ae*ff + af*ef)/det;
               double tt = (-af*ee + ae*ef)/det;
               if (ss > 0 && tt > 0 && ss+tt < 1) {
                  double qx = ax+ss*ex+tt*fx;
                  double qy = ay+ss*ey+tt*fy;
                  double qz = az+ss*ez+tt*fz;
                  n2 = qx*qx + qy*qy + qz*qz;
                  if (n2 < best) {
                     best = n2;
                     p[0] = qx; p[1] = qy; p[2] = qz;
                  }
               }
            }
         }
      }
      return best > 64*EPS;
   }

   private double[] myUnitNrms = new double[3*8];
   private final double[] myMinPnt = new double[3];

   // incident face normals, used by computeDir
   private double[] myFaceNrms = new double[3*8];

   // ------------------------------------------------------------------
   // Orientation
   // ------------------------------------------------------------------

   private static final double EPS = Math.ulp(1.0)/2;
   private static final double ORIENT_ERRBOUND = (7+56*EPS)*EPS;

   /**
    * Returns the sign (+1 or -1, never 0) of (d-a) . ((b-a) x (c-a)) for the
    * perturbed points; +1 means that d is on the side of the plane of (a, b,
    * c) toward which its normal (right-hand rule) points.
    */
   int orient3d (
      int ia, Vector3d a, int ib, Vector3d b,
      int ic, Vector3d c, int id, Vector3d d) {
      double r1x = b.x-a.x, r1y = b.y-a.y, r1z = b.z-a.z;
      double r2x = c.x-a.x, r2y = c.y-a.y, r2z = c.z-a.z;
      double r3x = d.x-a.x, r3y = d.y-a.y, r3z = d.z-a.z;
      double m1 = r1y*r2z, m2 = r1z*r2y;
      double m3 = r1z*r2x, m4 = r1x*r2z;
      double m5 = r1x*r2y, m6 = r1y*r2x;
      double det = r3x*(m1-m2) + r3y*(m3-m4) + r3z*(m5-m6);
      double perm =
         Math.abs(r3x)*(Math.abs(m1)+Math.abs(m2)) +
         Math.abs(r3y)*(Math.abs(m3)+Math.abs(m4)) +
         Math.abs(r3z)*(Math.abs(m5)+Math.abs(m6));
      if (Math.abs(det) > ORIENT_ERRBOUND*perm) {
         return det > 0 ? 1 : -1;
      }
      numFilterFails++;
      return orient3dExact (ia, a, ib, b, ic, c, id, d);
   }

   /**
    * The float filter of {@link #orient3d} alone: returns the sign of the
    * orientation of the unperturbed points if the filter certifies it,
    * and 0 otherwise (then {@link #orient3dExact} gives the answer).
    */
   static int orient3dFilter (Vector3d a, Vector3d b, Vector3d c, Vector3d d) {
      double r1x = b.x-a.x, r1y = b.y-a.y, r1z = b.z-a.z;
      double r2x = c.x-a.x, r2y = c.y-a.y, r2z = c.z-a.z;
      double r3x = d.x-a.x, r3y = d.y-a.y, r3z = d.z-a.z;
      double m1 = r1y*r2z, m2 = r1z*r2y;
      double m3 = r1z*r2x, m4 = r1x*r2z;
      double m5 = r1x*r2y, m6 = r1y*r2x;
      double det = r3x*(m1-m2) + r3y*(m3-m4) + r3z*(m5-m6);
      double perm =
         Math.abs(r3x)*(Math.abs(m1)+Math.abs(m2)) +
         Math.abs(r3y)*(Math.abs(m3)+Math.abs(m4)) +
         Math.abs(r3z)*(Math.abs(m5)+Math.abs(m6));
      if (Math.abs(det) > ORIENT_ERRBOUND*perm) {
         return det > 0 ? 1 : -1;
      }
      return 0;
   }

   // work storage for exact evaluation
   private int[] myIds = new int[4];
   private Vector3d[] myPnts = new Vector3d[4];
   private double[] myMat = new double[16];
   private double[] myAcc = new double[4096];
   private double[] myTmp = new double[4096];
   private double[] myTerm = new double[16];
   private double[] myTerm2 = new double[16];

   /**
    * Exact perturbed orientation; see {@link #orient3d}.
    */
   int orient3dExact (
      int ia, Vector3d a, int ib, Vector3d b,
      int ic, Vector3d c, int id, Vector3d d) {
      // fast paths: exact unperturbed sign from exact differences, and,
      // if that is zero, a filtered first order eps term
      int s0 = exactDiffSign (a, b, c, d);
      if (s0 == 1 || s0 == -1) {
         numExactDiff++;
         return s0;
      }
      else if (s0 == 0) {
         int s1 = filteredD1Sign (ia, a, ib, b, ic, c, id, d);
         if (s1 != 0) {
            numDegenerate++;
            numFilteredD1++;
            return s1;
         }
      }
      numFullExpansion++;
      return orient3dPerturbed (ia, a, ib, b, ic, c, id, d);
   }

   private double[] myD = new double[9];
   private double[] myE1 = new double[8];
   private double[] myE2 = new double[8];

   /**
    * Exact sign of (d-a).((b-a)x(c-a)) for the unperturbed points if the
    * coordinate differences are exact, else 2 (unknown).
    */
   private int exactDiffSign (Vector3d a, Vector3d b, Vector3d c, Vector3d d) {
      double[] r = myD;
      if (!exactDiff (b.x, a.x, r, 0) || !exactDiff (b.y, a.y, r, 1) ||
          !exactDiff (b.z, a.z, r, 2) || !exactDiff (c.x, a.x, r, 3) ||
          !exactDiff (c.y, a.y, r, 4) || !exactDiff (c.z, a.z, r, 5) ||
          !exactDiff (d.x, a.x, r, 6) || !exactDiff (d.y, a.y, r, 7) ||
          !exactDiff (d.z, a.z, r, 8)) {
         return 2;
      }
      // det of rows r1 = (r0,r1,r2), r2 = (r3,r4,r5), r3 = (r6,r7,r8)
      int alen = 0;
      alen = addTriple (r[0], r[4], r[8], 1, alen);
      alen = addTriple (r[1], r[5], r[6], 1, alen);
      alen = addTriple (r[2], r[3], r[7], 1, alen);
      alen = addTriple (r[2], r[4], r[6], -1, alen);
      alen = addTriple (r[1], r[3], r[8], -1, alen);
      alen = addTriple (r[0], r[5], r[7], -1, alen);
      for (int i=alen-1; i>=0; i--) {
         if (myAcc[i] != 0) {
            return myAcc[i] > 0 ? 1 : -1;
         }
      }
      return 0;
   }

   private static boolean exactDiff (double x, double y, double[] r, int k) {
      double d = x - y;
      // Two_Diff tail
      double bv = x - d;
      double av = d + bv;
      double tail = (x - av) + (bv - y);
      r[k] = d;
      return tail == 0;
   }

   /**
   * Adds sgn*f0*f1*f2 exactly to the accumulator myAcc.
   */
   private int addTriple (double f0, double f1, double f2, int sgn, int alen) {
      if (f0 == 0 || f1 == 0 || f2 == 0) {
         return alen;
      }
      myE1[0] = sgn*f0;
      int tlen = scaleExpansion (myE1, 1, f1, myE2);
      tlen = scaleExpansion (myE2, tlen, f2, myE1);
      int nlen = expansionSum (myAcc, alen, myE1, tlen, myTmp);
      double[] swap = myAcc; myAcc = myTmp; myTmp = swap;
      return nlen;
   }

   /**
    * Sign of the first order eps coefficient of (d-a).((b-a)x(c-a)), if
    * it can be determined reliably in floating point; else 0. This is
    * sum_r e_r . dO/dp_r, with dO/db = (c-a)x(d-a), dO/dc = (d-a)x(b-a),
    * dO/dd = (b-a)x(c-a) and dO/da = -(dO/db + dO/dc + dO/dd).
    */
   private int filteredD1Sign (
      int ia, Vector3d a, int ib, Vector3d b,
      int ic, Vector3d c, int id, Vector3d d) {
      boolean ea = hasDir (ia), eb = hasDir (ib);
      boolean ec = hasDir (ic), ed = hasDir (id);
      if (!ea && !eb && !ec && !ed) {
         return 0;
      }
      double ux = b.x-a.x, uy = b.y-a.y, uz = b.z-a.z;
      double vx = c.x-a.x, vy = c.y-a.y, vz = c.z-a.z;
      double wx = d.x-a.x, wy = d.y-a.y, wz = d.z-a.z;
      // gb = v x w, gc = w x u, gd = u x v, with absolute versions
      double gbx = vy*wz-vz*wy, gby = vz*wx-vx*wz, gbz = vx*wy-vy*wx;
      double gcx = wy*uz-wz*uy, gcy = wz*ux-wx*uz, gcz = wx*uy-wy*ux;
      double gdx = uy*vz-uz*vy, gdy = uz*vx-ux*vz, gdz = ux*vy-uy*vx;
      double abx = Math.abs(vy*wz)+Math.abs(vz*wy);
      double aby = Math.abs(vz*wx)+Math.abs(vx*wz);
      double abz = Math.abs(vx*wy)+Math.abs(vy*wx);
      double acx = Math.abs(wy*uz)+Math.abs(wz*uy);
      double acy = Math.abs(wz*ux)+Math.abs(wx*uz);
      double acz = Math.abs(wx*uy)+Math.abs(wy*ux);
      double adx = Math.abs(uy*vz)+Math.abs(uz*vy);
      double ady = Math.abs(uz*vx)+Math.abs(ux*vz);
      double adz = Math.abs(ux*vy)+Math.abs(uy*vx);
      double sum = 0;
      double perm = 0;
      if (eb) {
         int o = 3*ib;
         sum += myDirs[o]*gbx + myDirs[o+1]*gby + myDirs[o+2]*gbz;
         perm += Math.abs(myDirs[o])*abx + Math.abs(myDirs[o+1])*aby +
            Math.abs(myDirs[o+2])*abz;
      }
      if (ec) {
         int o = 3*ic;
         sum += myDirs[o]*gcx + myDirs[o+1]*gcy + myDirs[o+2]*gcz;
         perm += Math.abs(myDirs[o])*acx + Math.abs(myDirs[o+1])*acy +
            Math.abs(myDirs[o+2])*acz;
      }
      if (ed) {
         int o = 3*id;
         sum += myDirs[o]*gdx + myDirs[o+1]*gdy + myDirs[o+2]*gdz;
         perm += Math.abs(myDirs[o])*adx + Math.abs(myDirs[o+1])*ady +
            Math.abs(myDirs[o+2])*adz;
      }
      if (ea) {
         int o = 3*ia;
         double gx = gbx+gcx+gdx, gy = gby+gcy+gdy, gz = gbz+gcz+gdz;
         sum -= myDirs[o]*gx + myDirs[o+1]*gy + myDirs[o+2]*gz;
         perm += Math.abs(myDirs[o])*(abx+acx+adx) +
            Math.abs(myDirs[o+1])*(aby+acy+ady) +
            Math.abs(myDirs[o+2])*(abz+acz+adz);
      }
      if (Math.abs(sum) > 32*EPS*perm) {
         return sum > 0 ? 1 : -1;
      }
      return 0;
   }

   /**
    * Exact perturbed orientation, from the full expansion of the perturbed
    * determinant.
    */
   int orient3dPerturbed (
      int ia, Vector3d a, int ib, Vector3d b,
      int ic, Vector3d c, int id, Vector3d d) {
      int[] ids = myIds;
      Vector3d[] pnts = myPnts;
      ids[0] = ia; ids[1] = ib; ids[2] = ic; ids[3] = id;
      pnts[0] = a; pnts[1] = b; pnts[2] = c; pnts[3] = d;
      // sort rows by id, tracking the parity
      int parity = 1;
      for (int i=1; i<4; i++) {
         for (int j=i; j>0 && ids[j-1] > ids[j]; j--) {
            int ti = ids[j]; ids[j] = ids[j-1]; ids[j-1] = ti;
            Vector3d tp = pnts[j]; pnts[j] = pnts[j-1]; pnts[j-1] = tp;
            parity = -parity;
         }
      }
      for (int i=1; i<4; i++) {
         if (ids[i] == ids[i-1]) {
            throw new IllegalArgumentException (
               "repeated point id " + ids[i]);
         }
      }
      // rows that carry an eps perturbation
      int epsRows = 0;
      for (int i=0; i<4; i++) {
         if (hasDir (ids[i])) {
            epsRows |= (1<<i);
         }
      }
      // det4 of rows (x, y, z, 1) is -(d-a).((b-a)x(c-a))
      int sgn = -parity;
      for (int si=0; si<mySoSRows.length; si++) {
         int[] srows = mySoSRows[si];
         int[] scols = mySoSCols[si];
         int smask = 0;
         for (int r : srows) {
            smask |= (1<<r);
         }
         int free = epsRows & ~smask;
         int maxk = Integer.bitCount (free);
         for (int k=0; k<=maxk; k++) {
            int s = coefficientSign (srows, scols, smask, free, k);
            if (s != 0) {
               if (si > 0 || k > 0) {
                  numDegenerate++;
               }
               if (si > 0) {
                  numSoS++;
               }
               return sgn*s;
            }
         }
      }
      // cannot happen: a monomial with 3 delta rows has coefficient +/-1
      throw new InternalError ("perturbed orientation is zero");
   }

   /**
    * Exact sign of the coefficient of eps^k in the coefficient of the delta
    * monomial (srows, scols): the sum, over the k-subsets T of the eps rows
    * {@code free}, of det4 of the matrix whose rows are unit vectors (for
    * rows in S), (e, 0) (for rows in T), and (p, 1) otherwise.
    */
   private int coefficientSign (
      int[] srows, int[] scols, int smask, int free, int k) {
      int alen = 0;
      // enumerate subsets T of free with k bits
      for (int t=free; ; t=(t-1)&free) {
         if (Integer.bitCount(t) == k) {
            buildMatrix (srows, scols, smask, t);
            alen = addDet4 (myMat, alen);
         }
         if (t == 0) {
            break;
         }
      }
      for (int i=alen-1; i>=0; i--) {
         if (myAcc[i] != 0) {
            return myAcc[i] > 0 ? 1 : -1;
         }
      }
      return 0;
   }

   private void buildMatrix (int[] srows, int[] scols, int smask, int tmask) {
      double[] m = myMat;
      for (int r=0; r<4; r++) {
         int b = 4*r;
         if ((smask & (1<<r)) != 0) {
            m[b] = m[b+1] = m[b+2] = m[b+3] = 0;
         }
         else if ((tmask & (1<<r)) != 0) {
            int o = 3*myIds[r];
            m[b] = myDirs[o];
            m[b+1] = myDirs[o+1];
            m[b+2] = myDirs[o+2];
            m[b+3] = 0;
         }
         else {
            Vector3d p = myPnts[r];
            m[b] = p.x;
            m[b+1] = p.y;
            m[b+2] = p.z;
            m[b+3] = 1;
         }
      }
      for (int i=0; i<srows.length; i++) {
         m[4*srows[i]+scols[i]] = 1;
      }
   }

   /**
    * Adds the exact Leibniz expansion of det(m) to the accumulator expansion
    * myAcc of length alen, returning the new length.
    */
   private int addDet4 (double[] m, int alen) {
      for (int pi=0; pi<24; pi++) {
         int[] p = PERMS[pi];
         double f0 = m[p[0]], f1 = m[4+p[1]], f2 = m[8+p[2]], f3 = m[12+p[3]];
         if (f0 == 0 || f1 == 0 || f2 == 0 || f3 == 0) {
            continue;
         }
         // exact product as an expansion in myTerm
         myTerm[0] = PERM_SIGNS[pi]*f0;
         int tlen = 1;
         tlen = scaleExpansion (myTerm, tlen, f1, myTerm2);
         tlen = scaleExpansion (myTerm2, tlen, f2, myTerm);
         tlen = scaleExpansion (myTerm, tlen, f3, myTerm2);
         if (alen + tlen > myTmp.length) {
            myTmp = new double[2*(alen+tlen)];
         }
         int nlen = expansionSum (myAcc, alen, myTerm2, tlen, myTmp);
         double[] swap = myAcc; myAcc = myTmp; myTmp = swap;
         alen = nlen;
         if (myAcc.length < myTmp.length) {
            myAcc = Arrays.copyOf (myAcc, myTmp.length);
         }
      }
      return alen;
   }

   // ------------------------------------------------------------------
   // Expansion arithmetic (Shewchuk), exact if no overflow/underflow
   // ------------------------------------------------------------------

   private static final double SPLITTER = 134217729.0; // 2^27 + 1

   /**
    * h = e * b, for a nonoverlapping expansion e sorted by increasing
    * magnitude; zero components are eliminated. Multiplication by 1 is
    * exact and copies e.
    */
   private static int scaleExpansion (double[] e, int elen, double b, double[] h) {
      if (b == 1) {
         System.arraycopy (e, 0, h, 0, elen);
         return elen;
      }
      double c = SPLITTER*b;
      double bhi = c - (c - b);
      double blo = b - bhi;
      int hlen = 0;
      // first component
      double enow = e[0];
      double q = enow*b;
      double err = twoProductTail (enow, b, bhi, blo, q);
      if (err != 0) {
         h[hlen++] = err;
      }
      for (int i=1; i<elen; i++) {
         enow = e[i];
         double p1 = enow*b;
         double p0 = twoProductTail (enow, b, bhi, blo, p1);
         // two-sum q + p0
         double sum = q + p0;
         double bv = sum - q;
         double av = sum - bv;
         double t = (q - av) + (p0 - bv);
         if (t != 0) {
            h[hlen++] = t;
         }
         // fast two-sum p1 + sum
         q = p1 + sum;
         t = sum - (q - p1);
         if (t != 0) {
            h[hlen++] = t;
         }
      }
      if (q != 0 || hlen == 0) {
         h[hlen++] = q;
      }
      return hlen;
   }

   private static double twoProductTail (
      double a, double b, double bhi, double blo, double x) {
      double c = SPLITTER*a;
      double ahi = c - (c - a);
      double alo = a - ahi;
      double err1 = x - (ahi*bhi);
      double err2 = err1 - (alo*bhi);
      double err3 = err2 - (ahi*blo);
      return (alo*blo) - err3;
   }

   private static boolean eFirst (double enow, double fnow) {
      return (fnow > enow) == (fnow > -enow);
   }

   /**
    * h = e + f, for nonoverlapping expansions sorted by increasing
    * magnitude (Shewchuk's linear_expansion_sum_zeroelim).
    */
   private static int expansionSum (
      double[] e, int elen, double[] f, int flen, double[] h) {
      if (elen == 0) {
         System.arraycopy (f, 0, h, 0, flen);
         return flen;
      }
      if (flen == 0) {
         System.arraycopy (e, 0, h, 0, elen);
         return elen;
      }
      int ei = 0, fi = 0, hlen = 0;
      double g0;
      if (eFirst (e[0], f[0])) {
         g0 = e[ei++];
      }
      else {
         g0 = f[fi++];
      }
      double g;
      if (ei < elen && (fi >= flen || eFirst (e[ei], f[fi]))) {
         g = e[ei++];
      }
      else {
         g = f[fi++];
      }
      // Fast_Two_Sum (g, g0) -> (Q, q)
      double Q = g + g0;
      double q = g0 - (Q - g);
      for (int count=2; count<elen+flen; count++) {
         if (ei < elen && (fi >= flen || eFirst (e[ei], f[fi]))) {
            g = e[ei++];
         }
         else {
            g = f[fi++];
         }
         // Fast_Two_Sum (g, q) -> (R, hh)
         double R = g + q;
         double hh = q - (R - g);
         // Two_Sum (Q, R) -> (Q, q)
         double x = Q + R;
         double bv = x - Q;
         double av = x - bv;
         q = (Q - av) + (R - bv);
         Q = x;
         if (hh != 0) {
            h[hlen++] = hh;
         }
      }
      if (q != 0) {
         h[hlen++] = q;
      }
      if (Q != 0 || hlen == 0) {
         h[hlen++] = Q;
      }
      return hlen;
   }

   // ------------------------------------------------------------------
   // Segment-triangle intersection
   // ------------------------------------------------------------------

   /**
    * Tests whether the perturbed segment (t, h) crosses the perturbed
    * triangle (p0, p1, p2). Returns 0 if not; otherwise +1 if t is on the
    * front (normal) side of the triangle and -1 if behind it, and sets
    * {@code pos} to an approximation of the intersection point (the limit
    * of the perturbed intersection point where that can be determined
    * easily) and {@code s[0]} to its parameter along the segment. If
    * {@code s} has length 2 or more, {@code s[1]} is set to the magnitude
    * of the denominator of the computed parameter, |n.(h - t)| for the
    * unnormalized triangle normal n, from which callers can bound the error
    * in {@code s[0]}; it is set to 0 if the parameter could not be computed
    * this way (first order or default estimate, or clamped to the
    * triangle), in which case {@code s[0]} is not reliable.
    */
   int intersectSegmentTriangle (
      int it, Vector3d pt, int ih, Vector3d ph,
      int i0, Vector3d p0, int i1, Vector3d p1, int i2, Vector3d p2,
      double[] s, Point3d pos) {
      int ot = orient3d (i0, p0, i1, p1, i2, p2, it, pt);
      int oh = orient3d (i0, p0, i1, p1, i2, p2, ih, ph);
      return intersectSegmentTriangle (
         it, pt, ih, ph, i0, p0, i1, p1, i2, p2, ot, oh, s, pos);
   }

   /**
    * Like {@link #intersectSegmentTriangle(int,Vector3d,int,Vector3d,int,
    * Vector3d,int,Vector3d,int,Vector3d,double[],Point3d)}, but with the
    * orientations of t and h with respect to the triangle's plane, as
    * computed by {@link #orient3d}(i0, p0, i1, p1, i2, p2, it, pt) and
    * (..., ih, ph), already known.
    */
   int intersectSegmentTriangle (
      int it, Vector3d pt, int ih, Vector3d ph,
      int i0, Vector3d p0, int i1, Vector3d p1, int i2, Vector3d p2,
      int ot, int oh, double[] s, Point3d pos) {
      if (ot == oh) {
         return 0;
      }
      int o01 = orient3d (it, pt, ih, ph, i0, p0, i1, p1);
      int o12 = orient3d (it, pt, ih, ph, i1, p1, i2, p2);
      if (o12 != o01) {
         return 0;
      }
      int o20 = orient3d (it, pt, ih, ph, i2, p2, i0, p0);
      if (o20 != o01) {
         return 0;
      }
      if (pos != null || s != null) {
         double[] denom = myDenom;
         double sv = crossingParameter (
            it, pt, ih, ph, i0, p0, i1, p1, i2, p2, denom);
         double sc = clampToTriangle (sv, pt, ph, p0, p1, p2);
         if (sc != sv) {
            denom[0] = 0;
            sv = sc;
         }
         if (s != null) {
            s[0] = sv;
            if (s.length > 1) {
               s[1] = denom[0];
            }
         }
         if (pos != null) {
            pos.combine (1-sv, pt, sv, ph);
         }
      }
      return ot;
   }

   /**
    * Clamps the parameter s of a point along segment (t, h) to the interval
    * of the segment whose projection into the plane of triangle (p0, p1,
    * p2) lies inside the triangle. When the segment is nearly parallel to
    * the plane, its crossing parameter is ill-conditioned, and could
    * otherwise place the point far outside the triangle.
    */
   private static double clampToTriangle (
      double s, Vector3d pt, Vector3d ph, Vector3d p0, Vector3d p1,
      Vector3d p2) {
      double ux = p1.x-p0.x, uy = p1.y-p0.y, uz = p1.z-p0.z;
      double vx = p2.x-p0.x, vy = p2.y-p0.y, vz = p2.z-p0.z;
      double nx = uy*vz-uz*vy, ny = uz*vx-ux*vz, nz = ux*vy-uy*vx;
      // project by dropping the dominant normal axis
      double ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
      int drop = (ax >= ay ? (ax >= az ? 0 : 2) : (ay >= az ? 1 : 2));
      double nd = (drop == 0 ? nx : (drop == 1 ? ny : nz));
      if (nd == 0) {
         return s;
      }
      // only clamp segments nearly parallel to the plane: otherwise the
      // crossing is well conditioned, and the projected direction may be
      // dominated by round-off
      double sx = ph.x-pt.x, sy = ph.y-pt.y, sz = ph.z-pt.z;
      double sn = Math.abs (sx*nx + sy*ny + sz*nz);
      double slen = Math.sqrt (sx*sx + sy*sy + sz*sz);
      double nlen = Math.sqrt (nx*nx + ny*ny + nz*nz);
      if (sn > CLAMP_SIN*slen*nlen) {
         return s;
      }
      double q0x = coord (p0, drop, 0), q0y = coord (p0, drop, 1);
      double q1x = coord (p1, drop, 0), q1y = coord (p1, drop, 1);
      double q2x = coord (p2, drop, 0), q2y = coord (p2, drop, 1);
      double tx = coord (pt, drop, 0), ty = coord (pt, drop, 1);
      double dx = coord (ph, drop, 0)-tx, dy = coord (ph, drop, 1)-ty;
      double sgn = (nd > 0 ? 1 : -1);
      double lo = 0, hi = 1;
      for (int k=0; k<3; k++) {
         double qkx = (k == 0 ? q0x : (k == 1 ? q1x : q2x));
         double qky = (k == 0 ? q0y : (k == 1 ? q1y : q2y));
         double qjx = (k == 0 ? q1x : (k == 1 ? q2x : q0x));
         double qjy = (k == 0 ? q1y : (k == 1 ? q2y : q0y));
         double ex = qjx-qkx, ey = qjy-qky;
         // inside: sgn*(e x (x - q_k)) >= 0, with x = t + s d
         double a = sgn*(ex*(ty-qky) - ey*(tx-qkx));
         double b = sgn*(ex*dy - ey*dx);
         if (b > 0) {
            lo = Math.max (lo, -a/b);
         }
         else if (b < 0) {
            hi = Math.min (hi, -a/b);
         }
         else if (a < 0) {
            return s; // no interval; leave s unchanged
         }
      }
      if (lo > hi || (s >= lo-CLAMP_MARGIN && s <= hi+CLAMP_MARGIN)) {
         // no interval, or s is inside it to within round-off
         return s;
      }
      return Math.max (lo, Math.min (hi, s));
   }

   // sine of the largest segment/plane angle for which clampToTriangle
   // is applied
   private static final double CLAMP_SIN = 0.02;

   // clampToTriangle leaves s unchanged if it is within this margin of
   // the interval (in units of the segment length), so that it corrects
   // only gross errors, and not round-off
   private static final double CLAMP_MARGIN = 1e-6;

   private static double coord (Vector3d p, int drop, int i) {
      // the two coordinates remaining after dropping axis 'drop'
      int axis = (drop+1+i)%3;
      return axis == 0 ? p.x : (axis == 1 ? p.y : p.z);
   }

   /**
    * Approximate parameter along (t, h) of its crossing with the plane of
    * (p0, p1, p2): from the unperturbed distances if they are not both
    * zero, else from the first order eps terms, else 0.5. Sets {@code
    * denom[0]} to the sum of the unperturbed distances (times the norm of
    * the unnormalized normal) in the first case, and to 0 otherwise.
    */
   private double crossingParameter (
      int it, Vector3d pt, int ih, Vector3d ph,
      int i0, Vector3d p0, int i1, Vector3d p1, int i2, Vector3d p2,
      double[] denom) {
      double ux = p1.x-p0.x, uy = p1.y-p0.y, uz = p1.z-p0.z;
      double vx = p2.x-p0.x, vy = p2.y-p0.y, vz = p2.z-p0.z;
      double nx = uy*vz-uz*vy, ny = uz*vx-ux*vz, nz = ux*vy-uy*vx;
      double tx = pt.x-p0.x, ty = pt.y-p0.y, tz = pt.z-p0.z;
      double hx = ph.x-p0.x, hy = ph.y-p0.y, hz = ph.z-p0.z;
      double dt = Math.abs (nx*tx + ny*ty + nz*tz);
      double dh = Math.abs (nx*hx + ny*hy + nz*hz);
      if (dt + dh > 0) {
         denom[0] = dt + dh;
         return dt/(dt+dh);
      }
      denom[0] = 0;
      // first order terms: d/deps of (x - p0) . n for x = t, h, with
      // dn = du x v + u x dv
      double e0x = 0, e0y = 0, e0z = 0;
      if (hasDir (i0)) {
         e0x = myDirs[3*i0]; e0y = myDirs[3*i0+1]; e0z = myDirs[3*i0+2];
      }
      double dux = -e0x, duy = -e0y, duz = -e0z;
      if (hasDir (i1)) {
         dux += myDirs[3*i1]; duy += myDirs[3*i1+1]; duz += myDirs[3*i1+2];
      }
      double dvx = -e0x, dvy = -e0y, dvz = -e0z;
      if (hasDir (i2)) {
         dvx += myDirs[3*i2]; dvy += myDirs[3*i2+1]; dvz += myDirs[3*i2+2];
      }
      double dnx = (duy*vz-duz*vy) + (uy*dvz-uz*dvy);
      double dny = (duz*vx-dux*vz) + (uz*dvx-ux*dvz);
      double dnz = (dux*vy-duy*vx) + (ux*dvy-uy*dvx);
      double dd0 = firstOrderDist (it, tx, ty, tz, e0x, e0y, e0z,
                                   nx, ny, nz, dnx, dny, dnz);
      double dd1 = firstOrderDist (ih, hx, hy, hz, e0x, e0y, e0z,
                                   nx, ny, nz, dnx, dny, dnz);
      if (dd0 + dd1 > 0) {
         return dd0/(dd0+dd1);
      }
      return 0.5;
   }

   /**
    * |(e_x - e_0).n + (x - p0).dn|, the first order eps term of the
    * distance of point x (id ix, x - p0 = r) from the plane.
    */
   private double firstOrderDist (
      int ix, double rx, double ry, double rz,
      double e0x, double e0y, double e0z,
      double nx, double ny, double nz, double dnx, double dny, double dnz) {
      double dex = -e0x, dey = -e0y, dez = -e0z;
      if (hasDir (ix)) {
         dex += myDirs[3*ix]; dey += myDirs[3*ix+1]; dez += myDirs[3*ix+2];
      }
      return Math.abs ((dex*nx + dey*ny + dez*nz) + (rx*dnx + ry*dny + rz*dnz));
   }

   // storage for the denominator returned by crossingParameter
   private final double[] myDenom = new double[1];
}
