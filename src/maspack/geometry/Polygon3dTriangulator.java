/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.*;

import maspack.matrix.*;
import maspack.util.LongHashSet;

/**
 * Triangulates planar polygons in 3D, with optional holes. A polygon is
 * given by an outer loop, oriented counterclockwise with respect to the
 * polygon's plane, and zero or more hole loops, oriented clockwise. The
 * plane is described by a frame whose z axis is the plane normal, and whose
 * x and y axes give the in-plane coordinates used for all 2D computations.
 *
 * <p>Holes are merged into the outer loop by bridges, after which an ear
 * clipper produces the triangles. The ear clipper never fails, in the
 * sense that a polygon with n vertices (after bridging) always yields n-2
 * triangles, using every loop edge exactly once. If no valid ear can be
 * found, as can happen for self-intersecting or badly degenerate input,
 * fallback ears are used, and the triangulation may then contain folded or
 * overlapping triangles; this is indicated by the return value of the
 * triangulate methods. Slivers are removed afterwards by edge flips where
 * possible. The 2D predicates use ordinary floating point arithmetic.
 *
 * <p>The core methods work with loops of indices into an array of vertex
 * positions. An optional set of undirected edges, keyed by {@link
 * #edgeKey}, can be shared between calls, so that diagonals created for
 * one polygon do not duplicate edges of another, as is needed when several
 * polygons that share vertices are triangulated for the same mesh.
 */
public class Polygon3dTriangulator {

   // tolerance scale used when the tolerance is set automatically
   private static final double AUTO_TOL_SCALE = 2e-11;

   // triangles with a quality (see triQuality) below this are improved by
   // edge flips; an equilateral triangle has quality 0.144
   static final double FLIP_QUALITY = 1e-3;

   static final double ZERO_EAR_TOL = 1e-12;

   // odd constant used to scramble long edge keys. Long.hashCode() is
   // the xor of the two halves, which collides badly for (i0,i1) pairs
   private static final long KEY_SCRAMBLE = 0x9E3779B97F4A7C15L;

   // settings
   private double myTolerance = -1;
   private boolean myImproveTriangles = true;
   private boolean myPreferZeroBridges = true;
   private LongHashSet myUserEdgeSet;

   // diagnostic counts
   private int myNumFallbackEars;
   private int myNumDuplicateEdges;

   // state for the current triangulate call
   private Point3d[] myPos;
   private LongHashSet myEdgeSet;
   private double myCtol;
   // in-plane axes u and w and origin o, from the plane frame
   private double myUx, myUy, myUz;
   private double myWx, myWy, myWz;
   private double myOx, myOy, myOz;

   /**
    * Creates a new triangulator with default settings.
    */
   public Polygon3dTriangulator() {
   }

   /**
    * Sets the distance below which distinct vertices are treated as
    * coincident when computing polygon wedges. A negative value (the
    * default) causes the tolerance to be computed for each polygon, as
    * {@code 2e-11} times the maximum absolute coordinate of its outer
    * loop vertices.
    *
    * @param tol coincidence tolerance, or a negative value for automatic
    */
   public void setTolerance (double tol) {
      myTolerance = tol;
   }

   /**
    * Queries the coincidence tolerance. See {@link #setTolerance}.
    *
    * @return coincidence tolerance, or a negative value if automatic
    */
   public double getTolerance() {
      return myTolerance;
   }

   /**
    * Sets whether slivers left by the ear clipper are removed by edge
    * flips. The default is {@code true}.
    *
    * @param enable if {@code true}, enables triangle improvement
    */
   public void setImproveTriangles (boolean enable) {
      myImproveTriangles = enable;
   }

   /**
    * Queries whether triangle improvement is enabled.
    *
    * @return {@code true} if triangle improvement is enabled
    */
   public boolean getImproveTriangles() {
      return myImproveTriangles;
   }

   /**
    * Sets whether, when a hole touches the outer boundary at a vertex,
    * holes are preferentially bridged by zero-length bridges between the
    * coincident vertices. Other bridges, from hole vertices next to the
    * touching point, can run along the hole's own edges. The default is
    * {@code true}.
    *
    * @param enable if {@code true}, zero-length bridges are preferred
    */
   public void setPreferZeroBridges (boolean enable) {
      myPreferZeroBridges = enable;
   }

   /**
    * Queries whether zero-length bridges are preferred.
    *
    * @return {@code true} if zero-length bridges are preferred
    */
   public boolean getPreferZeroBridges() {
      return myPreferZeroBridges;
   }

   /**
    * Sets an edge set to be shared by calls to the index-based triangulate
    * methods. It contains keys, formed by {@link #edgeKey}, for undirected
    * edges between vertex indices. Diagonals that would duplicate an edge
    * in the set are avoided where possible, and each call adds to it the
    * edges of its loops and the diagonals it creates. When several polygons
    * are triangulated for the same mesh, the edges of all their loops should
    * be added first, using {@link #addLoopEdges}. If no edge set is
    * specified (the default), a temporary one is used for each call.
    *
    * @param edges shared edge set, or {@code null}
    */
   public void setEdgeSet (LongHashSet edges) {
      myUserEdgeSet = edges;
   }

   /**
    * Queries the shared edge set. See {@link #setEdgeSet}.
    *
    * @return shared edge set, or {@code null}
    */
   public LongHashSet getEdgeSet() {
      return myUserEdgeSet;
   }

   /**
    * Adds the edges of a loop of vertex indices to the shared edge set. Does
    * nothing if no edge set has been specified.
    *
    * @param loop loop of vertex indices, or {@code null}
    */
   public void addLoopEdges (int[] loop) {
      if (myUserEdgeSet != null) {
         addLoopEdges (myUserEdgeSet, loop);
      }
   }

   private static void addLoopEdges (LongHashSet edges, int[] loop) {
      if (loop == null) {
         return;
      }
      for (int k=0; k<loop.length; k++) {
         edges.add (edgeKey (loop[k], loop[(k+1)%loop.length]));
      }
   }

   /**
    * Returns the number of fallback ears, which were not valid ears,
    * clipped since this triangulator was created or its counts were last
    * cleared.
    *
    * @return number of fallback ears
    */
   public int numFallbackEars() {
      return myNumFallbackEars;
   }

   /**
    * Returns the number of ears or bridges that created duplicate edges
    * since this triangulator was created or its counts were last cleared.
    *
    * @return number of duplicate edges
    */
   public int numDuplicateEdges() {
      return myNumDuplicateEdges;
   }

   /**
    * Clears the counts returned by {@link #numFallbackEars} and {@link
    * #numDuplicateEdges}.
    */
   public void clearCounts() {
      myNumFallbackEars = 0;
      myNumDuplicateEdges = 0;
   }

   /**
    * Returns a hash key for the undirected edge between vertex indices
    * {@code i0} and {@code i1}, as used by the edge set.
    *
    * @param i0 first vertex index
    * @param i1 second vertex index
    * @return key for the edge
    */
   public static long edgeKey (int i0, int i1) {
      if (i0 > i1) {
         int tmp = i0; i0 = i1; i1 = tmp;
      }
      // scrambled (bijectively) so that Long hash codes spread well
      return ((((long)i0) << 32) | (i1 & 0xffffffffL))*KEY_SCRAMBLE;
   }

   /**
    * Computes a frame for a plane, whose z axis is the plane normal and
    * whose origin is a point on the plane. Choosing an origin near the
    * polygon avoids cancellation in the in-plane coordinates for polygons far
    * from the world origin.
    *
    * @param TPW returns the frame, with respect to world
    * @param nrm plane normal (need not be normalized). If it is zero or
    * NaN, the z axis is used instead.
    * @param origin frame origin, or {@code null} for the world origin
    */
   public static void computePlaneFrame (
      RigidTransform3d TPW, Vector3d nrm, Point3d origin) {
      Vector3d n = new Vector3d(nrm);
      if (n.norm() == 0 || Double.isNaN(n.x)) {
         n.set (0, 0, 1);
      }
      else {
         n.normalize();
      }
      Vector3d u = new Vector3d();
      Vector3d w = new Vector3d();
      u.perpendicular (n);
      u.normalize();
      w.cross (n, u);
      RotationMatrix3d R = TPW.R;
      R.m00 = u.x; R.m01 = w.x; R.m02 = n.x;
      R.m10 = u.y; R.m11 = w.y; R.m12 = n.y;
      R.m20 = u.z; R.m21 = w.z; R.m22 = n.z;
      if (origin != null) {
         TPW.p.set (origin);
      }
      else {
         TPW.p.setZero();
      }
   }

   /**
    * Computes the (unnormalized) Newell normal of a loop of vertex
    * indices. Its length is twice the area of the loop.
    */
   private static void computeNormal (
      Vector3d nrm, Point3d[] pos, int[] loop) {
      nrm.setZero();
      int n = loop.length;
      for (int k=0; k<n; k++) {
         Point3d p0 = pos[loop[k]];
         Point3d p1 = pos[loop[(k+1)%n]];
         nrm.x += (p0.y-p1.y)*(p0.z+p1.z);
         nrm.y += (p0.z-p1.z)*(p0.x+p1.x);
         nrm.z += (p0.x-p1.x)*(p0.y+p1.y);
      }
   }

   /**
    * Triangulates a polygon, given by loops of indices into an array of
    * vertex positions, whose plane is described by a frame. Triangles are
    * added to {@code tris} as index triples, oriented counterclockwise
    * about the frame's z axis.
    *
    * @param tris receives the triangles
    * @param pos vertex positions
    * @param outer outer loop, counterclockwise about the frame's z axis
    * @param holes hole loops, clockwise about the frame's z axis, or {@code
    * null}
    * @param TPW frame for the polygon's plane, whose z axis is the plane
    * normal
    * @return {@code true} if no fallback ears or duplicate edges were
    * needed. Otherwise, some triangles may be folded or duplicate edges.
    */
   public boolean triangulate (
      ArrayList<int[]> tris, Point3d[] pos, int[] outer, List<int[]> holes,
      RigidTransform3d TPW) {

      int nfallbacks = myNumFallbackEars;
      int ndups = myNumDuplicateEdges;

      myPos = pos;
      RotationMatrix3d R = TPW.R;
      myUx = R.m00; myUy = R.m10; myUz = R.m20;
      myWx = R.m01; myWy = R.m11; myWz = R.m21;
      myOx = TPW.p.x; myOy = TPW.p.y; myOz = TPW.p.z;
      if (myTolerance >= 0) {
         myCtol = myTolerance;
      }
      else {
         double max = 0;
         for (int id : outer) {
            max = Math.max (max, pos[id].infinityNorm());
         }
         myCtol = AUTO_TOL_SCALE*max;
      }
      if (myUserEdgeSet != null) {
         myEdgeSet = myUserEdgeSet;
      }
      else {
         myEdgeSet = new LongHashSet();
      }
      addLoopEdges (myEdgeSet, outer);
      if (holes != null) {
         for (int[] hole : holes) {
            addLoopEdges (myEdgeSet, hole);
         }
      }
      int[] poly = outer;
      if (holes != null && holes.size() > 0) {
         poly = bridgeHoles (poly, new ArrayList<>(holes));
      }
      int t0 = tris.size();
      earClip (tris, poly);
      if (myImproveTriangles &&
          myNumDuplicateEdges == ndups && tris.size()-t0 > 1) {
         improveTriangles (tris, t0, poly);
      }
      myPos = null;
      myEdgeSet = null;
      return (myNumFallbackEars == nfallbacks &&
              myNumDuplicateEdges == ndups);
   }

   /**
    * Triangulates a polygon, given by loops of indices into an array of
    * vertex positions, whose plane is described by a normal. The plane
    * frame is computed by {@link #computePlaneFrame}, with the first outer
    * vertex as origin. Triangles are added to {@code tris} as index
    * triples, oriented counterclockwise about the normal.
    *
    * @param tris receives the triangles
    * @param pos vertex positions
    * @param outer outer loop, counterclockwise about the normal
    * @param holes hole loops, clockwise about the normal, or {@code null}
    * @param nrm plane normal (need not be normalized), or {@code null}, in
    * which case it is computed from the outer loop, which is then
    * counterclockwise about it by definition
    * @return {@code true} if no fallback ears or duplicate edges were
    * needed. Otherwise, some triangles may be folded or duplicate edges.
    */
   public boolean triangulate (
      ArrayList<int[]> tris, Point3d[] pos, int[] outer, List<int[]> holes,
      Vector3d nrm) {
      if (nrm == null) {
         nrm = new Vector3d();
         computeNormal (nrm, pos, outer);
      }
      RigidTransform3d TPW = new RigidTransform3d();
      computePlaneFrame (TPW, nrm, pos[outer[0]]);
      return triangulate (tris, pos, outer, holes, TPW);
   }

   /**
    * Triangulates a polygon given by loops of vertices, using their {@code
    * pnt} positions. Unlike the index-based methods, the loops are
    * reoriented as needed: the outer loop is made counterclockwise about
    * the plane normal, and the holes clockwise. Triangles are added to
    * {@code tris}, oriented counterclockwise about the normal. Vertices are
    * identified by reference, so a vertex that appears more than once is
    * treated as a single vertex. The shared edge set, if any, is not used.
    *
    * @param tris receives the triangles
    * @param outer outer loop
    * @param holes hole loops, or {@code null}
    * @param nrm plane normal (need not be normalized), or {@code null}, in
    * which case it is computed from the outer loop
    * @return {@code true} if no fallback ears or duplicate edges were
    * needed. Otherwise, some triangles may be folded or duplicate edges.
    */
   public boolean triangulate (
      ArrayList<Vertex3d[]> tris, Iterable<Vertex3d> outer,
      List<? extends Iterable<Vertex3d>> holes, Vector3d nrm) {

      IdentityHashMap<Vertex3d,Integer> idxMap = new IdentityHashMap<>();
      ArrayList<Vertex3d> vtxs = new ArrayList<>();
      int[] outerIdxs = loopIndices (outer, idxMap, vtxs);
      ArrayList<int[]> holeIdxs = null;
      if (holes != null) {
         holeIdxs = new ArrayList<>();
         for (Iterable<Vertex3d> hole : holes) {
            holeIdxs.add (loopIndices (hole, idxMap, vtxs));
         }
      }
      if (outerIdxs.length < 3) {
         return outerIdxs.length == 0;
      }
      Point3d[] pos = new Point3d[vtxs.size()];
      for (int i=0; i<pos.length; i++) {
         pos[i] = vtxs.get(i).pnt;
      }
      if (nrm == null) {
         nrm = new Vector3d();
         computeNormal (nrm, pos, outerIdxs);
      }
      // orient loops about the normal
      Vector3d lnrm = new Vector3d();
      computeNormal (lnrm, pos, outerIdxs);
      if (lnrm.dot (nrm) < 0) {
         reverse (outerIdxs);
      }
      if (holeIdxs != null) {
         for (int[] hole : holeIdxs) {
            computeNormal (lnrm, pos, hole);
            if (lnrm.dot (nrm) > 0) {
               reverse (hole);
            }
         }
      }
      LongHashSet userEdges = myUserEdgeSet;
      myUserEdgeSet = null;
      ArrayList<int[]> itris = new ArrayList<>();
      boolean valid;
      try {
         valid = triangulate (itris, pos, outerIdxs, holeIdxs, nrm);
      }
      finally {
         myUserEdgeSet = userEdges;
      }
      for (int[] tri : itris) {
         tris.add (new Vertex3d[] {
               vtxs.get(tri[0]), vtxs.get(tri[1]), vtxs.get(tri[2]) });
      }
      return valid;
   }

   /**
    * Triangulates a face, using the {@code pnt} positions of its vertices.
    * Triangles are added to {@code tris}, with the same orientation as the
    * face. This handles non-convex faces correctly.
    *
    * @param tris receives the triangles
    * @param face face to triangulate
    * @return {@code true} if no fallback ears or duplicate edges were
    * needed. Otherwise, some triangles may be folded or duplicate edges.
    */
   public boolean triangulate (ArrayList<Vertex3d[]> tris, Face face) {
      Vertex3d[] vtxs = face.getVertices();
      if (vtxs.length == 3) {
         tris.add (vtxs);
         return true;
      }
      return triangulate (tris, Arrays.asList (vtxs), null, null);
   }

   private static int[] loopIndices (
      Iterable<Vertex3d> loop, IdentityHashMap<Vertex3d,Integer> idxMap,
      ArrayList<Vertex3d> vtxs) {
      ArrayList<Integer> idxs = new ArrayList<>();
      for (Vertex3d vtx : loop) {
         Integer idx = idxMap.get (vtx);
         if (idx == null) {
            idx = vtxs.size();
            idxMap.put (vtx, idx);
            vtxs.add (vtx);
         }
         idxs.add (idx);
      }
      int[] res = new int[idxs.size()];
      for (int k=0; k<res.length; k++) {
         res[k] = idxs.get(k);
      }
      return res;
   }

   private static void reverse (int[] loop) {
      int n = loop.length;
      for (int i=0; i<n/2; i++) {
         int tmp = loop[i]; loop[i] = loop[n-1-i]; loop[n-1-i] = tmp;
      }
   }

   // in-plane coordinates

   private double x (Point3d p) {
      return myUx*(p.x-myOx) + myUy*(p.y-myOy) + myUz*(p.z-myOz);
   }

   private double y (Point3d p) {
      return myWx*(p.x-myOx) + myWy*(p.y-myOy) + myWz*(p.z-myOz);
   }

   /**
    * Quality of a triangle projected into the plane: its signed area
    * divided by the sum of its squared edge lengths. Scale invariant, and
    * small for slivers.
    */
   static double triQuality (int[] tri, double[] xy) {
      double x0 = xy[2*tri[0]], y0 = xy[2*tri[0]+1];
      double x1 = xy[2*tri[1]], y1 = xy[2*tri[1]+1];
      double x2 = xy[2*tri[2]], y2 = xy[2*tri[2]+1];
      double l2 =
         sqr(x1-x0) + sqr(y1-y0) + sqr(x2-x1) + sqr(y2-y1) +
         sqr(x0-x2) + sqr(y0-y2);
      return l2 > 0 ? orient2d (x0, y0, x1, y1, x2, y2)/l2 : 0;
   }

   /**
    * Improves the triangulation of a polygon, given by the triangles in
    * {@code tris} starting at {@code t0}, by flipping interior diagonals of
    * poor-quality triangles whenever this increases the minimum quality of
    * the two triangles sharing the diagonal. The ear clipper can leave
    * slivers, typically as its final triangle, when the polygon has
    * consecutive nearly collinear vertices; these can usually be removed by
    * a flip. Edges of the polygon itself, and diagonals that would duplicate
    * an existing edge, are never flipped.
    */
   private void improveTriangles (
      ArrayList<int[]> tris, int t0, int[] poly) {

      int ntris = tris.size()-t0;
      // quick check for poor triangles
      boolean anyPoor = false;
      for (int t=0; t<ntris && !anyPoor; t++) {
         int[] tri = tris.get(t0+t);
         Point3d p0 = myPos[tri[0]];
         Point3d p1 = myPos[tri[1]];
         Point3d p2 = myPos[tri[2]];
         double x0 = x(p0), y0 = y(p0);
         double x1 = x(p1), y1 = y(p1);
         double x2 = x(p2), y2 = y(p2);
         double l2 =
            sqr(x1-x0) + sqr(y1-y0) + sqr(x2-x1) + sqr(y2-y1) +
            sqr(x0-x2) + sqr(y0-y2);
         if (orient2d (x0, y0, x1, y1, x2, y2) < FLIP_QUALITY*l2) {
            anyPoor = true;
         }
      }
      if (!anyPoor) {
         return;
      }
      // local vertex numbering, and projected coordinates
      HashMap<Integer,Integer> local = new HashMap<>();
      int[][] ltris = new int[ntris][];
      ArrayList<Integer> gids = new ArrayList<>();
      for (int t=0; t<ntris; t++) {
         int[] tri = tris.get(t0+t);
         int[] lt = new int[3];
         for (int k=0; k<3; k++) {
            Integer l = local.get (tri[k]);
            if (l == null) {
               l = gids.size();
               local.put (tri[k], l);
               gids.add (tri[k]);
            }
            lt[k] = l;
         }
         ltris[t] = lt;
      }
      double[] xy = new double[2*gids.size()];
      for (int l=0; l<gids.size(); l++) {
         Point3d p = myPos[gids.get(l)];
         xy[2*l] = x (p);
         xy[2*l+1] = y (p);
      }
      double[] q = new double[ntris];
      for (int t=0; t<ntris; t++) {
         q[t] = triQuality (ltris[t], xy);
      }
      LongHashSet polyEdges = new LongHashSet();
      for (int k=0; k<poly.length; k++) {
         polyEdges.add (edgeKey (poly[k], poly[(k+1)%poly.length]));
      }
      int maxFlips = 4*ntris;
      boolean flipped = true;
      while (flipped && maxFlips > 0) {
         flipped = false;
         for (int t=0; t<ntris && maxFlips > 0; t++) {
            if (q[t] >= FLIP_QUALITY) {
               continue;
            }
            int[] ti = ltris[t];
            for (int k=0; k<3 && !flipped; k++) {
               int u = ti[k], v = ti[(k+1)%3], p = ti[(k+2)%3];
               if (polyEdges.contains (edgeKey (gids.get(u), gids.get(v)))) {
                  continue;
               }
               // find the other triangle (v,u,r) sharing edge (u,v)
               int s = -1, r = -1;
               for (int j=0; j<ntris && s == -1; j++) {
                  if (j == t) {
                     continue;
                  }
                  int[] tj = ltris[j];
                  for (int m=0; m<3; m++) {
                     if (tj[m] == v && tj[(m+1)%3] == u) {
                        s = j;
                        r = tj[(m+2)%3];
                        break;
                     }
                  }
               }
               if (s == -1 || r == p) {
                  continue;
               }
               int gp = gids.get(p), gr = gids.get(r);
               if (gp == gr || myEdgeSet.contains (edgeKey (gp, gr))) {
                  continue;
               }
               int[] na = new int[] { u, r, p };
               int[] nb = new int[] { r, v, p };
               double qa = triQuality (na, xy);
               double qb = triQuality (nb, xy);
               if (Math.min (qa, qb) > Math.min (q[t], q[s])) {
                  myEdgeSet.remove (edgeKey (gids.get(u), gids.get(v)));
                  myEdgeSet.add (edgeKey (gp, gr));
                  ltris[t] = na;
                  ltris[s] = nb;
                  q[t] = qa;
                  q[s] = qb;
                  flipped = true;
                  maxFlips--;
               }
            }
            if (flipped) {
               break;
            }
         }
      }
      for (int t=0; t<ntris; t++) {
         int[] tri = tris.get(t0+t);
         for (int k=0; k<3; k++) {
            tri[k] = gids.get (ltris[t][k]);
         }
      }
   }

   /**
    * Merges holes into the outer loop by bridges, returning the resulting
    * weakly simple polygon.
    */
   private int[] bridgeHoles (int[] outer, ArrayList<int[]> holes) {

      ArrayList<Integer> poly = new ArrayList<>();
      for (int id : outer) {
         poly.add (id);
      }
      // process holes in order of decreasing maximum x
      ArrayList<int[]> sorted = new ArrayList<>(holes);
      Collections.sort (sorted, (h0, h1) ->
         Double.compare (maxX (h1), maxX (h0)));
      for (int hidx=0; hidx<sorted.size(); hidx++) {
         int[] hole = sorted.get(hidx);
         // hole vertex with maximum x
         int ihmax = 0;
         double xmax = Double.NEGATIVE_INFINITY;
         for (int k=0; k<hole.length; k++) {
            double x = x (myPos[hole[k]]);
            if (x > xmax) {
               xmax = x;
               ihmax = k;
            }
         }
         // find the closest polygon vertex such that the bridge does not
         // cross, or run along, any edge of the polygon or remaining holes.
         // Try the max-x hole vertex first, then the others.
         int ih = ihmax;
         int best = -1;
         int bestAny = -1;
         double bestAnyDist = Double.POSITIVE_INFINITY;
         if (myPreferZeroBridges) {
            // a zero-length bridge, between coincident vertices of a hole
            // and the polygon (where the hole touches it), is preferred:
            // other bridges from a hole vertex next to the touching point
            // can run along the hole's own edges
            double ctol = myCtol;
            for (int jh=0; jh<hole.length && best == -1; jh++) {
               Point3d ph = myPos[hole[jh]];
               for (int k=0; k<poly.size(); k++) {
                  if (myPos[poly.get(k)].distance (ph) <= ctol &&
                      bridgeInWedges (k, poly, jh, hole)) {
                     best = k;
                     ih = jh;
                     break;
                  }
               }
            }
         }
         for (int j=0; j<hole.length && best == -1; j++) {
            int jh = (ihmax+j)%hole.length;
            Point3d ph = myPos[hole[jh]];
            double hx = x (ph);
            double hy = y (ph);
            double bestDist = Double.POSITIVE_INFINITY;
            for (int k=0; k<poly.size(); k++) {
               int id = poly.get(k);
               if (myEdgeSet.contains (edgeKey (id, hole[jh]))) {
                  continue;
               }
               Point3d po = myPos[id];
               double ox = x (po);
               double oy = y (po);
               double d = (ox-hx)*(ox-hx) + (oy-hy)*(oy-hy);
               if (j == 0 && d < bestAnyDist) {
                  bestAnyDist = d;
                  bestAny = k;
               }
               if (d < bestDist &&
                   bridgeInWedges (k, poly, jh, hole) &&
                   !bridgeCrosses (hx, hy, ox, oy, id, hole[jh], poly,
                                   sorted, hidx)) {
                  bestDist = d;
                  best = k;
                  ih = jh;
               }
            }
         }
         if (best == -1) {
            ih = ihmax;
            best = bestAny;
            if (best == -1) {
               best = 0;
               myNumDuplicateEdges++;
            }
         }
         int ido = poly.get(best);
         ArrayList<Integer> insert = new ArrayList<>();
         for (int k=0; k<=hole.length; k++) {
            insert.add (hole[(ih+k)%hole.length]);
         }
         insert.add (ido);
         poly.addAll (best+1, insert);
         myEdgeSet.add (edgeKey (ido, hole[ih]));
      }
      // remove consecutive duplicate indices, which occur when a hole is
      // bridged at a vertex it shares with the polygon
      int n = poly.size();
      int[] res = new int[n];
      int cnt = 0;
      for (int k=0; k<n; k++) {
         int id = poly.get(k);
         if (cnt == 0 || res[cnt-1] != id) {
            res[cnt++] = id;
         }
      }
      while (cnt > 1 && res[cnt-1] == res[0]) {
         cnt--;
      }
      return cnt < n ? Arrays.copyOf (res, cnt) : res;
   }

   /**
    * Returns the angle, measured CCW from (bx,by) about (vx,vy), of the
    * region wedge at v, whose boundary arrives from a and leaves toward b
    * with the region on its left.
    */
   static double wedgeAngle (
      double vx, double vy, double ax, double ay, double bx, double by) {
      double angA = Math.atan2 (ay-vy, ax-vx);
      double angB = Math.atan2 (by-vy, bx-vx);
      double wa = angA - angB;
      if (wa <= 0) wa += 2*Math.PI;
      return wa;
   }

   /**
    * Returns the angle of direction (dx,dy), measured CCW from (bx,by)
    * about (vx,vy), in the range [0, 2 pi).
    */
   static double relAngle (
      double vx, double vy, double bx, double by, double dx, double dy) {
      double wd = Math.atan2 (dy, dx) - Math.atan2 (by-vy, bx-vx);
      if (wd < 0) wd += 2*Math.PI;
      return wd;
   }

   /**
    * Checks that a bridge from hole vertex hole[jh] to polygon vertex
    * poly[k] lies strictly inside the region wedges at both ends. At poly
    * vertices that occur more than once, after earlier bridges, this picks
    * the occurrence the bridge can attach to without crossing. For a
    * zero-length bridge, between coincident vertices of touching
    * boundaries, the hole's own (exterior) wedge must instead lie inside
    * the polygon wedge, which is checked using its bisector.
    */
   private boolean bridgeInWedges (
      int k, ArrayList<Integer> poly, int jh, int[] hole) {
      int n = poly.size();
      int m = hole.length;
      Point3d pv = myPos[poly.get(k)];
      Point3d hv = myPos[hole[jh]];
      // neighbors, skipping any that coincide with the vertex itself (as
      // occur after zero-length bridges)
      double ctol = myCtol;
      Point3d pa = pv, pb = pv, ha = hv, hb = hv;
      for (int j=1; j<n && pa.distance (pv) <= ctol; j++) {
         pa = myPos[poly.get((k-j+n)%n)];
      }
      for (int j=1; j<n && pb.distance (pv) <= ctol; j++) {
         pb = myPos[poly.get((k+j)%n)];
      }
      for (int j=1; j<m && ha.distance (hv) <= ctol; j++) {
         ha = myPos[hole[(jh-j+m)%m]];
      }
      for (int j=1; j<m && hb.distance (hv) <= ctol; j++) {
         hb = myPos[hole[(jh+j)%m]];
      }
      double vx = x(pv), vy = y(pv);
      double hx = x(hv), hy = y(hv);
      double dx = hx-vx, dy = hy-vy;
      double wp = wedgeAngle (vx, vy, x(pa), y(pa), x(pb), y(pb));
      if (dx*dx + dy*dy <= ctol*ctol) {
         // bisector of the hole's exterior wedge, which runs CCW from
         // incoming edge a to outgoing edge b
         double hax = x(ha), hay = y(ha);
         double angA = Math.atan2 (hay-hy, hax-hx);
         double wh = 2*Math.PI - wedgeAngle (hx, hy, hax, hay, x(hb), y(hb));
         double ang = angA + wh/2;
         dx = Math.cos (ang);
         dy = Math.sin (ang);
         double wd = relAngle (vx, vy, x(pb), y(pb), dx, dy);
         return wd > 0 && wd < wp;
      }
      double wd = relAngle (vx, vy, x(pb), y(pb), dx, dy);
      if (!(wd > 0 && wd < wp)) {
         return false;
      }
      double wh = wedgeAngle (hx, hy, x(ha), y(ha), x(hb), y(hb));
      wd = relAngle (hx, hy, x(hb), y(hb), -dx, -dy);
      return wd > 0 && wd < wh;
   }

   private double maxX (int[] cycle) {
      double xmax = Double.NEGATIVE_INFINITY;
      for (int id : cycle) {
         xmax = Math.max (xmax, x (myPos[id]));
      }
      return xmax;
   }

   static double orient2d (
      double ax, double ay, double bx, double by, double cx, double cy) {
      return (bx-ax)*(cy-ay) - (by-ay)*(cx-ax);
   }

   static boolean segmentsCross (
      double ax, double ay, double bx, double by,
      double cx, double cy, double dx, double dy) {
      double o1 = orient2d (ax, ay, bx, by, cx, cy);
      double o2 = orient2d (ax, ay, bx, by, dx, dy);
      double o3 = orient2d (cx, cy, dx, dy, ax, ay);
      double o4 = orient2d (cx, cy, dx, dy, bx, by);
      return ((o1 > 0 && o2 < 0) || (o1 < 0 && o2 > 0)) &&
             ((o3 > 0 && o4 < 0) || (o3 < 0 && o4 > 0));
   }

   /**
    * Returns true if (px,py) lies on the segment (a,b), strictly between
    * its endpoints, to within round-off.
    */
   static boolean onSegmentInterior (
      double px, double py, double ax, double ay, double bx, double by) {
      double ux = bx-ax, uy = by-ay;
      double l2 = ux*ux + uy*uy;
      if (l2 == 0) {
         return false;
      }
      double t = ((px-ax)*ux + (py-ay)*uy)/l2;
      if (t <= 1e-10 || t >= 1-1e-10) {
         return false;
      }
      double o = orient2d (ax, ay, bx, by, px, py);
      return o*o <= 1e-20*l2*l2;
   }

   private boolean cycleCrosses (
      double ax, double ay, double bx, double by, int ida, int idb,
      List<Integer> cycle) {
      int n = cycle.size();
      for (int k=0; k<n; k++) {
         int i0 = cycle.get(k);
         int i1 = cycle.get((k+1)%n);
         if (i0 == ida || i0 == idb || i1 == ida || i1 == idb) {
            continue;
         }
         Point3d p0 = myPos[i0];
         Point3d p1 = myPos[i1];
         double x0 = x(p0), y0 = y(p0);
         double x1 = x(p1), y1 = y(p1);
         if (segmentsCross (ax, ay, bx, by, x0, y0, x1, y1) ||
             onSegmentInterior (x0, y0, ax, ay, bx, by) ||
             onSegmentInterior (x1, y1, ax, ay, bx, by)) {
            return true;
         }
      }
      return false;
   }

   private boolean bridgeCrosses (
      double hx, double hy, double ox, double oy, int ido, int idh,
      ArrayList<Integer> poly, ArrayList<int[]> holes, int hidx) {
      if (cycleCrosses (hx, hy, ox, oy, ido, idh, poly)) {
         return true;
      }
      for (int j=hidx; j<holes.size(); j++) {
         ArrayList<Integer> cycle = new ArrayList<>();
         for (int id : holes.get(j)) {
            cycle.add (id);
         }
         if (cycleCrosses (hx, hy, ox, oy, ido, idh, cycle)) {
            return true;
         }
      }
      return false;
   }

   /**
    * Ear clipping that never fails. Spikes (zero-area ears where the
    * boundary doubles back) and ears with coincident neighbors are clipped
    * first. Other ears are chosen in tiers: valid ears (convex or
    * zero-area, empty, no duplicate edge) with the best shape; otherwise
    * ears with no duplicate edge and the largest signed area; otherwise any
    * ear with distinct vertices. If there is no valid ear, the polygon is
    * first split along a valid diagonal if one exists. Triangles are added
    * to {@code tris} as vertex index triples, oriented CCW in the plane.
    */
   private void earClip (ArrayList<int[]> tris, int[] poly) {

      int n = poly.length;
      if (n < 3) {
         return;
      }
      double[] xs = new double[n];
      double[] ys = new double[n];
      for (int k=0; k<n; k++) {
         Point3d p = myPos[poly[k]];
         xs[k] = x (p);
         ys[k] = y (p);
      }
      int[] prev = new int[n];
      int[] next = new int[n];
      for (int k=0; k<n; k++) {
         prev[k] = (k-1+n)%n;
         next[k] = (k+1)%n;
      }
      int remaining = n;
      int start = 0;
      while (remaining > 3) {
         int bestValid = -1;
         double bestValidQ = Double.NEGATIVE_INFINITY;
         int bestNoDup = -1;
         double bestNoDupQ = Double.NEGATIVE_INFINITY;
         int bestDistinct = -1;
         double bestDistinctQ = Double.NEGATIVE_INFINITY;
         int spike = -1;
         int i = start;
         for (int cnt=0; cnt<remaining; cnt++, i=next[i]) {
            int ip = prev[i];
            int in = next[i];
            int gp = poly[ip], gi = poly[i], gn = poly[in];
            if (gp == gi || gi == gn || gp == gn) {
               continue;
            }
            double area = orient2d (
               xs[ip], ys[ip], xs[i], ys[i], xs[in], ys[in]);
            double l2 =
               sqr(xs[i]-xs[ip]) + sqr(ys[i]-ys[ip]) +
               sqr(xs[in]-xs[i]) + sqr(ys[in]-ys[i]) +
               sqr(xs[ip]-xs[in]) + sqr(ys[ip]-ys[in]);
            double q = (l2 > 0 ? area/l2 : 0);
            if (Math.abs(q) <= ZERO_EAR_TOL &&
                !myEdgeSet.contains (edgeKey (gp, gn))) {
               double ctol = 1e-20*l2;
               if (((xs[i]-xs[ip])*(xs[in]-xs[i]) +
                    (ys[i]-ys[ip])*(ys[in]-ys[i])) < 0 ||
                   sqr(xs[i]-xs[ip]) + sqr(ys[i]-ys[ip]) <= ctol ||
                   sqr(xs[in]-xs[i]) + sqr(ys[in]-ys[i]) <= ctol) {
                  // spike (the boundary doubles back on itself at i) or
                  // coincident neighbor. Clip these first: vertices on
                  // doubled-back edges, or coincident with the corners of
                  // a positive ear, can make that ear fold. A triangle
                  // using a zero-length edge is degenerate anyway.
                  spike = i;
                  break;
               }
            }
            if (q > bestDistinctQ) {
               bestDistinctQ = q;
               bestDistinct = i;
            }
            if (myEdgeSet.contains (edgeKey (gp, gn))) {
               continue;
            }
            if (q > bestNoDupQ) {
               bestNoDupQ = q;
               bestNoDup = i;
            }
            // zero-area ears (coincident or collinear vertices) are accepted
            // as valid: clipping them leaves the polygon's shape unchanged,
            // whereas a non-empty positive ear would fold
            if (q > -ZERO_EAR_TOL && q > bestValidQ &&
                (q <= ZERO_EAR_TOL ||
                 earIsEmpty (ip, i, in, poly, xs, ys, prev, next, remaining))) {
               bestValidQ = q;
               bestValid = i;
            }
         }
         if (spike == -1 && bestValid == -1) {
            // no valid ear, as can happen for weakly simple polygons that
            // touch themselves at several points. Split along a valid
            // diagonal instead, if there is one.
            int[] diag = findDiagonal (start, remaining, poly, xs, ys,
                                       prev, next);
            if (diag != null) {
               int[] poly0 = subPolygon (diag[0], diag[1], poly, next);
               int[] poly1 = subPolygon (diag[1], diag[0], poly, next);
               myEdgeSet.add (edgeKey (poly[diag[0]], poly[diag[1]]));
               earClip (tris, poly0);
               earClip (tris, poly1);
               return;
            }
         }
         int ear;
         if (spike != -1) {
            ear = spike;
         }
         else if (bestValid != -1) {
            ear = bestValid;
         }
         else if (bestNoDup != -1) {
            ear = bestNoDup;
            myNumFallbackEars++;
         }
         else if (bestDistinct != -1) {
            ear = bestDistinct;
            myNumFallbackEars++;
            myNumDuplicateEdges++;
         }
         else {
            ear = start;
            myNumFallbackEars++;
            myNumDuplicateEdges++;
         }
         int ip = prev[ear];
         int in = next[ear];
         tris.add (new int[] { poly[ip], poly[ear], poly[in] });
         myEdgeSet.add (edgeKey (poly[ip], poly[in]));
         next[ip] = in;
         prev[in] = ip;
         start = in;
         remaining--;
      }
      int i0 = start;
      int i1 = next[i0];
      int i2 = next[i1];
      tris.add (new int[] { poly[i0], poly[i1], poly[i2] });
   }

   static double sqr (double x) {
      return x*x;
   }

   private boolean earIsEmpty (
      int ip, int i, int in, int[] poly, double[] xs, double[] ys,
      int[] prev, int[] next, int remaining) {
      int gp = poly[ip], gi = poly[i], gn = poly[in];
      double l2 =
         sqr(xs[i]-xs[ip]) + sqr(ys[i]-ys[ip]) +
         sqr(xs[in]-xs[i]) + sqr(ys[in]-ys[i]) +
         sqr(xs[ip]-xs[in]) + sqr(ys[ip]-ys[in]);
      double tol = ZERO_EAR_TOL*l2;
      double ctol = 1e-20*l2;
      int k = next[in];
      for (int cnt=0; cnt<remaining-3; cnt++, k=next[k]) {
         int gk = poly[k];
         if (gk == gp || gk == gi || gk == gn) {
            continue;
         }
         double xk = xs[k], yk = ys[k];
         int corner = -1;
         if (sqr(xk-xs[ip]) + sqr(yk-ys[ip]) <= ctol) {
            corner = 0;
         }
         else if (sqr(xk-xs[i]) + sqr(yk-ys[i]) <= ctol) {
            corner = 1;
         }
         else if (sqr(xk-xs[in]) + sqr(yk-ys[in]) <= ctol) {
            corner = 2;
         }
         if (corner != -1) {
            // coincident (to within round-off) with an ear corner, as at a
            // point where the polygon touches itself. The ear is blocked
            // if an edge leaving k enters the ear's sector at that corner.
            if (inEarSector (corner, prev[k], ip, i, in, xs, ys, tol) ||
                inEarSector (corner, next[k], ip, i, in, xs, ys, tol)) {
               return false;
            }
            continue;
         }
         // points on the ear's boundary also block it: a reflex vertex
         // lying on the diagonal (ip,in) would make the remaining polygon
         // touch itself
         double o0 = orient2d (xs[ip], ys[ip], xs[i], ys[i], xk, yk);
         double o1 = orient2d (xs[i], ys[i], xs[in], ys[in], xk, yk);
         double o2 = orient2d (xs[in], ys[in], xs[ip], ys[ip], xk, yk);
         if (o0 >= -tol && o1 >= -tol && o2 >= -tol) {
            return false;
         }
      }
      return true;
   }

   /**
    * Returns the indices of the remaining polygon from position a to
    * position b, inclusive, following next[].
    */
   static int[] subPolygon (int a, int b, int[] poly, int[] next) {
      int cnt = 1;
      for (int k=a; k!=b; k=next[k]) {
         cnt++;
      }
      int[] sub = new int[cnt];
      int j = 0;
      for (int k=a; k!=b; k=next[k]) {
         sub[j++] = poly[k];
      }
      sub[j] = poly[b];
      return sub;
   }

   /**
    * Returns true if direction (dx,dy) points strictly into the interior
    * wedge of the CCW polygon at position k.
    */
   private boolean inPolyWedge (
      int k, double dx, double dy, double[] xs, double[] ys,
      int[] prev, int[] next) {
      int a = prev[k];
      int b = next[k];
      // skip neighbors coincident with k
      double ctol2 = sqr(myCtol);
      while (a != k && sqr(xs[a]-xs[k]) + sqr(ys[a]-ys[k]) <= ctol2) {
         a = prev[a];
      }
      while (b != k && sqr(xs[b]-xs[k]) + sqr(ys[b]-ys[k]) <= ctol2) {
         b = next[b];
      }
      double wa = wedgeAngle (xs[k], ys[k], xs[a], ys[a], xs[b], ys[b]);
      double wd = relAngle (xs[k], ys[k], xs[b], ys[b], dx, dy);
      return wd > 0 && wd < wa;
   }

   /**
    * Finds the shortest diagonal (a,b) of the remaining polygon that lies
    * strictly inside the interior wedges at both ends and neither crosses
    * nor touches any polygon edge. Returns null if there is none.
    */
   private int[] findDiagonal (
      int start, int remaining, int[] poly, double[] xs, double[] ys,
      int[] prev, int[] next) {
      int[] idxs = new int[remaining];
      int k = start;
      for (int c=0; c<remaining; c++, k=next[k]) {
         idxs[c] = k;
      }
      int[] best = null;
      double bestLen = Double.POSITIVE_INFINITY;
      for (int ia=0; ia<remaining; ia++) {
         int a = idxs[ia];
         for (int ib=ia+2; ib<remaining; ib++) {
            int b = idxs[ib];
            if (ia == 0 && ib == remaining-1) {
               continue; // adjacent
            }
            if (poly[a] == poly[b]) {
               continue;
            }
            double dx = xs[b]-xs[a];
            double dy = ys[b]-ys[a];
            double len = dx*dx + dy*dy;
            if (len == 0 || len >= bestLen) {
               continue;
            }
            if (myEdgeSet.contains (edgeKey (poly[a], poly[b]))) {
               continue;
            }
            if (!inPolyWedge (a, dx, dy, xs, ys, prev, next) ||
                !inPolyWedge (b, -dx, -dy, xs, ys, prev, next)) {
               continue;
            }
            boolean blocked = false;
            for (int c=0; c<remaining && !blocked; c++) {
               int k0 = idxs[c];
               int k1 = next[k0];
               if (k0 != a && k0 != b &&
                   onSegmentInterior (
                      xs[k0], ys[k0], xs[a], ys[a], xs[b], ys[b])) {
                  blocked = true;
               }
               else if (k0 == a || k0 == b || k1 == a || k1 == b) {
                  continue;
               }
               else if (segmentsCross (
                           xs[a], ys[a], xs[b], ys[b],
                           xs[k0], ys[k0], xs[k1], ys[k1]) ||
                        onSegmentInterior (
                           xs[a], ys[a], xs[k0], ys[k0], xs[k1], ys[k1]) ||
                        onSegmentInterior (
                           xs[b], ys[b], xs[k0], ys[k0], xs[k1], ys[k1])) {
                  blocked = true;
               }
            }
            if (!blocked) {
               bestLen = len;
               best = new int[] { a, b };
            }
         }
      }
      return best;
   }

   /**
    * Returns true if point j lies strictly inside the sector of the CCW
    * triangle (ip,i,in) at the given corner (0, 1 or 2).
    */
   static boolean inEarSector (
      int corner, int j, int ip, int i, int in,
      double[] xs, double[] ys, double tol) {
      double xj = xs[j], yj = ys[j];
      double o0 = orient2d (xs[ip], ys[ip], xs[i], ys[i], xj, yj);
      double o1 = orient2d (xs[i], ys[i], xs[in], ys[in], xj, yj);
      double o2 = orient2d (xs[in], ys[in], xs[ip], ys[ip], xj, yj);
      switch (corner) {
         case 0: return o0 > tol && o2 > tol;
         case 1: return o0 > tol && o1 > tol;
         default: return o1 > tol && o2 > tol;
      }
   }
}
