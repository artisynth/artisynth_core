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
import maspack.util.LongHashSet;

/**
 * Geometric kernel of {@link CSGBuilder}: finds all edge-face intersections
 * between two meshes, and computes the winding level of a vertex of one mesh
 * with respect to the other by a ray test. All decisions are made by the
 * exact predicates of {@link CSGPredicates}, for one symbolic perturbation
 * keyed by global vertex ids (vertex i of mesh0 has id i, vertex j of mesh1
 * has id n0 + j), so that the answers are mutually consistent. Faster tests
 * are used only where they cannot disagree with the exact predicates.
 */
class CSGKernel {

   CSGBuilder.MeshData myM0;
   CSGBuilder.MeshData myM1;
   BVTree myTree0;
   BVTree myTree1;
   double myMaxLength;
   CSGPredicates myPreds;

   // work storage for edge-face tests
   private Point3d myWork = new Point3d();
   private double[] myCoords = new double[3];
   private double[] mySDenom = new double[2];

   // coefficient c of the error bound c*L^3/D on an edge parameter s
   // computed as dt/(dt+dh), where dt and dh are the distances (times the
   // norm of the unnormalized face normal) of the edge ends from the face
   // plane, D = dt+dh, and L bounds all lengths involved: dt and dh each
   // have rounding error below about 42 ulp * L^3 (the fast orient3d bound
   // in RobustPreds), and the error in s is at most that divided by D
   static final double S_ERR_COEF = 64*Math.ulp(1.0);
   // mask of face pairs that may intersect, for the current leaf pair
   private boolean[] myPairMask = new boolean[16];

   int numEdgeFaceTests;   // edge-face tests performed
   int numRayFaceTests;    // ray-face tests performed

   /**
    * Receives every edge-face hit found by {@link #scan}.
    */
   interface HitHandler {
      /**
       * Called for each hit.
       *
       * @param edgeMesh mesh (0 or 1) of the edge
       * @param edge edge index in that mesh
       * @param face face index in the other mesh
       * @param sigma +1 if the edge's tail is in front of the face and its
       * head behind it, -1 otherwise
       * @param s parameter of the intersection point along the edge's
       * canonical half-edge, from tail (0) to head (1)
       * @param sErr bound on the error in {@code s} (1 if unknown)
       * @param pos intersection point (may be reused by the caller)
       */
      void hit (
         int edgeMesh, int edge, int face, int sigma, double s, double sErr,
         Point3d pos);
   }

   CSGKernel (
      CSGBuilder.MeshData m0, CSGBuilder.MeshData m1, BVTree tree0, BVTree tree1,
      double maxLength, CSGPredicates preds) {
      myM0 = m0;
      myPreds = preds;
      myM1 = m1;
      myTree0 = tree0;
      myTree1 = tree1;
      myMaxLength = maxLength;
   }

   /**
    * Finds all intersections between edges of one mesh and faces of the
    * other, reporting each to {@code handler} exactly once, in an order
    * determined by the trees and the meshes. Each edge is tested by its
    * canonical half-edge, within the leaf pair containing that half-edge's
    * face.
    *
    * @param handler receives the hits
    * @param nodes0 if non-null, the leaf nodes of tree0 from a previous
    * traversal, paired with {@code nodes1}
    * @param nodes1 leaf nodes of tree1 paired with {@code nodes0}
    */
   void scan (
      HitHandler handler, ArrayList<BVNode> nodes0, ArrayList<BVNode> nodes1) {
      for (int i=0; i<nodes0.size(); i++) {
         Boundable[] elems0 = nodes0.get(i).getElements();
         Boundable[] elems1 = nodes1.get(i).getElements();
         if (!markCandidateFacePairs (elems0, elems1)) {
            continue;
         }
         int n1 = elems1.length;
         for (int i0=0; i0<elems0.length; i0++) {
            if (!(elems0[i0] instanceof Face)) {
               continue;
            }
            int f0 = ((Face)elems0[i0]).getIndex();
            for (int i1=0; i1<n1; i1++) {
               if (!myPairMask[i0*n1+i1] || !(elems1[i1] instanceof Face)) {
                  continue;
               }
               int f1 = ((Face)elems1[i1]).getIndex();
               int signs = myPairSigns[i0*n1+i1];
               testFaceEdges (
                  handler, myM0, f0, myM1, f1, signs < 0 ? -1 : signs & 0x3f);
               testFaceEdges (
                  handler, myM1, f1, myM0, f0, signs < 0 ? -1 : signs >> 6);
            }
         }
      }
   }

   /**
    * Tests the edges of face {@code fe} of mesh {@code E} whose canonical
    * half-edge lies in {@code fe} against face {@code ff} of mesh {@code
    * F}. If {@code signs} is not -1, it gives the orientations of the
    * vertices of {@code fe} with respect to the plane of {@code ff} (see
    * {@link #planeSigns}); edges whose ends have the same orientation are
    * then skipped, and the orientations are not recomputed.
    */
   private void testFaceEdges (
      HitHandler handler, CSGBuilder.MeshData E, int fe, CSGBuilder.MeshData F,
      int ff, int signs) {
      int[] fv = F.faceVtxs;
      Point3d p0 = F.pos[fv[3*ff]];
      Point3d p1 = F.pos[fv[3*ff+1]];
      Point3d p2 = F.pos[fv[3*ff+2]];
      for (int k=0; k<3; k++) {
         int he = 3*fe+k;
         if (!E.isCanonical (he)) {
            continue;
         }
         numEdgeFaceTests++;
         int ot = 0, oh = 0;
         if (signs != -1) {
            ot = unpackSign (signs, k);
            oh = unpackSign (signs, (k+1)%3);
            if (ot == oh) {
               continue;
            }
         }
         int vt = E.tail (he);
         int vh = E.head (he);
         Point3d pt = E.pos[vt];
         Point3d ph = E.pos[vh];
         int sigma;
         double s = 0;
         double denom = 0;
         int res = RobustPreds.intersectSegmentTriangleFast (
            myCoords, pt, ph, p0, p1, p2, myMaxLength);
         if (res > 0) {
            sigma = ((res & RobustPreds.TAIL_OUTSIDE) != 0 ? 1 : -1);
            s = myCoords[0];
            myWork.combine (1-s, pt, s, ph);
            denom = crossingDenominator (pt, ph, p0, p1, p2);
         }
         else if (res == 0 || segmentTriangleBoxesDisjoint (pt, ph, p0, p1, p2)) {
            sigma = 0;
         }
         else {
            int b = F.vtxBase;
            if (signs != -1) {
               sigma = myPreds.intersectSegmentTriangle (
                  E.vtxBase+vt, pt, E.vtxBase+vh, ph, b+fv[3*ff], p0,
                  b+fv[3*ff+1], p1, b+fv[3*ff+2], p2, ot, oh,
                  mySDenom, myWork);
            }
            else {
               sigma = myPreds.intersectSegmentTriangle (
                  E.vtxBase+vt, pt, E.vtxBase+vh, ph, b+fv[3*ff], p0,
                  b+fv[3*ff+1], p1, b+fv[3*ff+2], p2, mySDenom, myWork);
            }
            s = mySDenom[0];
            denom = mySDenom[1];
         }
         if (sigma != 0) {
            double l = myMaxLength;
            double sErr = 1;
            if (denom > 0) {
               sErr = Math.min (1, S_ERR_COEF*l*l*l/denom);
            }
            handler.hit (E.meshNum, E.heEdge[he], ff, sigma, s, sErr, myWork);
         }
      }
   }

   /**
    * Returns |n.(ph - pt)|, with n the unnormalized normal of triangle (p0,
    * p1, p2).
    */
   private static double crossingDenominator (
      Point3d pt, Point3d ph, Point3d p0, Point3d p1, Point3d p2) {
      double ux = p1.x-p0.x, uy = p1.y-p0.y, uz = p1.z-p0.z;
      double vx = p2.x-p0.x, vy = p2.y-p0.y, vz = p2.z-p0.z;
      double nx = uy*vz-uz*vy, ny = uz*vx-ux*vz, nz = ux*vy-uy*vx;
      return Math.abs (nx*(ph.x-pt.x) + ny*(ph.y-pt.y) + nz*(ph.z-pt.z));
   }

   /**
    * Returns true if the bounding boxes of segment (pt, ph) and triangle
    * (p0, p1, p2) are strictly disjoint (exact comparisons), so that they
    * cannot intersect under any infinitesimal perturbation.
    */
   private static boolean segmentTriangleBoxesDisjoint (
      Point3d pt, Point3d ph, Point3d p0, Point3d p1, Point3d p2) {
      return (disjoint (pt.x, ph.x, p0.x, p1.x, p2.x) ||
              disjoint (pt.y, ph.y, p0.y, p1.y, p2.y) ||
              disjoint (pt.z, ph.z, p0.z, p1.z, p2.z));
   }

   private static boolean disjoint (
      double s0, double s1, double t0, double t1, double t2) {
      double smin = Math.min (s0, s1);
      double smax = Math.max (s0, s1);
      return ((smin > t0 && smin > t1 && smin > t2) ||
              (smax < t0 && smax < t1 && smax < t2));
   }

   /**
    * Sets myPairMask to indicate which face pairs in the leaf element
    * arrays may intersect, excluding pairs whose bounding boxes are
    * strictly disjoint, or where either face lies definitely on one side of
    * the other's plane. These tests cannot disagree with the exact
    * predicate. Returns false if no pair may intersect.
    */
   private boolean markCandidateFacePairs (
      Boundable[] elems0, Boundable[] elems1) {
      int n0 = elems0.length;
      int n1 = elems1.length;
      if (myPairMask.length < n0*n1 || myPairSigns.length < n0*n1) {
         myPairMask = new boolean[n0*n1];
         myPairSigns = new int[n0*n1];
      }
      double[] c0 = myM0.coords;
      double[] c1 = myM1.coords;
      int[] fv0 = myM0.faceOffs;
      int[] fv1 = myM1.faceOffs;
      boolean any = false;
      for (int i0=0; i0<n0; i0++) {
         int k0 = -1;
         if (elems0[i0] instanceof Face) {
            k0 = 3*((Face)elems0[i0]).getIndex();
         }
         for (int i1=0; i1<n1; i1++) {
            boolean may = false;
            int signs = -1;
            if (k0 != -1 && elems1[i1] instanceof Face) {
               int k1 = 3*((Face)elems1[i1]).getIndex();
               may = (!RobustPreds.triangleBoxesDisjoint (
                         c0, fv0[k0], fv0[k0+1], fv0[k0+2],
                         c1, fv1[k1], fv1[k1+1], fv1[k1+2]) &&
                      !RobustPreds.triangleOnOneSideFast (
                         c0, fv0[k0], fv0[k0+1], fv0[k0+2],
                         c1, fv1[k1], fv1[k1+1], fv1[k1+2], myMaxLength) &&
                      !RobustPreds.triangleOnOneSideFast (
                         c1, fv1[k1], fv1[k1+1], fv1[k1+2],
                         c0, fv0[k0], fv0[k0+1], fv0[k0+2], myMaxLength));
               if (may && myExactOneSide) {
                  // (nearly) coplanar faces: decide exactly, under the
                  // perturbation, whether one lies wholly on one side of
                  // the other's plane, which is cheaper than testing all
                  // edges against the faces. The orientations are kept
                  // for the edge tests.
                  int sa = planeSigns (myM0, k0/3, myM1, k1/3);
                  may = !allSame (sa);
                  if (may) {
                     int sb = planeSigns (myM1, k1/3, myM0, k0/3);
                     may = !allSame (sb);
                     signs = sa | (sb << 6);
                  }
               }
            }
            myPairMask[i0*n1+i1] = may;
            myPairSigns[i0*n1+i1] = signs;
            any |= may;
         }
      }
      return any;
   }

   // if true, face pairs not rejected by the fast filters are tested
   // exactly for one face lying on one side of the other's plane
   boolean myExactOneSide = true;

   // per face pair of the current leaf pair: packed orientations from
   // planeSigns, face0 vertices in bits 0-5 and face1 vertices in bits
   // 6-11, or -1 if not computed
   private int[] myPairSigns = new int[0];

   // exact (filter failing) plane orientations, keyed by face and vertex
   // global ids, so that they are computed once per compute
   private LongHashSet myPosPlaneSigns = new LongHashSet();
   private LongHashSet myNegPlaneSigns = new LongHashSet();
   long numPlaneSignCacheHits;

   /**
    * Returns the orientations (under the perturbation) of the three
    * vertices of face fa of mesh A with respect to the plane of face fb of
    * mesh B, packed 2 bits per vertex (1: +1, 2: -1), vertex k in bits
    * 2k, 2k+1. Uses the same argument order as the edge tests, so the
    * signs are the same ones they would compute.
    */
   private int planeSigns (
      CSGBuilder.MeshData A, int fa, CSGBuilder.MeshData B, int fb) {
      int[] fvb = B.faceVtxs;
      int b0 = fvb[3*fb], b1 = fvb[3*fb+1], b2 = fvb[3*fb+2];
      int bb = B.vtxBase;
      Point3d q0 = B.pos[b0], q1 = B.pos[b1], q2 = B.pos[b2];
      long fgid = (B.meshNum == 0 ? fb : myM0.numFaces() + fb);
      int packed = 0;
      for (int k=0; k<3; k++) {
         int va = A.faceVtxs[3*fa+k];
         Point3d p = A.pos[va];
         int s = CSGPredicates.orient3dFilter (q0, q1, q2, p);
         if (s == 0) {
            long key = (fgid << 32) | (A.vtxBase+va);
            if (myPosPlaneSigns.contains (key)) {
               s = 1;
               numPlaneSignCacheHits++;
            }
            else if (myNegPlaneSigns.contains (key)) {
               s = -1;
               numPlaneSignCacheHits++;
            }
            else {
               s = myPreds.orient3d (
                  bb+b0, q0, bb+b1, q1, bb+b2, q2, A.vtxBase+va, p);
               (s > 0 ? myPosPlaneSigns : myNegPlaneSigns).add (key);
            }
         }
         packed |= (s > 0 ? 1 : 2) << (2*k);
      }
      return packed;
   }

   private static int unpackSign (int packed, int k) {
      return ((packed >> (2*k)) & 3) == 1 ? 1 : -1;
   }

   private static boolean allSame (int packed) {
      return packed == 0x15 || packed == 0x2a;
   }

   /**
    * Returns the winding level of vertex {@code v} of mesh {@code M} with
    * respect to the closed mesh {@code N}: minus the sum of the crossing
    * signs of the segment from the vertex to a point vertically above
    * {@code N}, using the same perturbation as the edge-face tests (the far
    * point gets id n0 + n1). Since the far point is strictly above {@code
    * N}, it has level 0 under any infinitesimal perturbation.
    */
   int rayLevel (CSGBuilder.MeshData M, int v, CSGBuilder.MeshData N) {
      Point3d p = M.pos[v];
      Point3d min = N.bmin;
      Point3d max = N.bmax;
      if (N.numFaces() == 0 ||
          p.x < min.x || p.x > max.x || p.y < min.y || p.y > max.y ||
          p.z < min.z || p.z > max.z) {
         // strictly outside the closed bounding box of N
         return 0;
      }
      double diag = max.distance (min);
      if (diag == 0) {
         diag = 1;
      }
      Point3d far = new Point3d (p.x, p.y, max.z + diag);
      int idv = M.vtxBase + v;
      int idfar = myM0.numVertices() + myM1.numVertices();
      // bound on all lengths and separations involved
      double maxlen = 2*(far.z - min.z) + 2*diag;
      int[] fv = N.faceVtxs;
      Point3d[] npos = N.pos;
      int sum = 0;
      for (int f=0; f<N.numFaces(); f++) {
         Point3d p0 = npos[fv[3*f]];
         Point3d p1 = npos[fv[3*f+1]];
         Point3d p2 = npos[fv[3*f+2]];
         // exact rejection: closed xy box of face excludes p, or face is
         // strictly below p
         if ((p.x < p0.x && p.x < p1.x && p.x < p2.x) ||
             (p.x > p0.x && p.x > p1.x && p.x > p2.x) ||
             (p.y < p0.y && p.y < p1.y && p.y < p2.y) ||
             (p.y > p0.y && p.y > p1.y && p.y > p2.y) ||
             (p.z > p0.z && p.z > p1.z && p.z > p2.z)) {
            continue;
         }
         numRayFaceTests++;
         int res = RobustPreds.intersectSegmentTriangleFast (
            null, p, far, p0, p1, p2, maxlen);
         if (res > 0) {
            sum += ((res & RobustPreds.TAIL_OUTSIDE) != 0 ? 1 : -1);
         }
         else if (res == -1) {
            int b = N.vtxBase;
            sum += myPreds.intersectSegmentTriangle (
               idv, p, idfar, far,
               b+fv[3*f], p0, b+fv[3*f+1], p1, b+fv[3*f+2], p2, null, null);
         }
      }
      return -sum;
   }
}
