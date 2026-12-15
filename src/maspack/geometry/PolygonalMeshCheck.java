/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;

import maspack.matrix.Point3d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.Vector3d;

/**
 * Checks a {@link PolygonalMesh} for topological and geometric defects, and
 * creates lists of the offending features. These are:
 *
 * <ul>
 * <li>open edges: edges with only one adjacent face;
 * <li>non-manifold edges: edges with more than two adjacent faces, or with
 * two adjacent faces that are inconsistently oriented;
 * <li>non-manifold vertices: vertices whose adjacent faces do not form a
 * single (open or closed) fan, or which are adjacent to a non-manifold edge;
 * <li>isolated vertices: vertices not adjacent to any face;
 * <li>zero-area faces: faces whose thickness, defined as twice their area
 * divided by the length of their longest edge (which is the smallest
 * altitude for a triangle), is less than or equal to a length tolerance;
 * <li>zero-length edges: edges whose length is less than or equal to the
 * length tolerance;
 * <li>self-intersections: pairs of faces that intersect at points other
 * than those of their shared vertices and edges. Computing these is
 * optional, since it is more expensive.
 * <li>sheet faces: faces that are not zero-area, but have an
 * opposite-facing, non-zero-area face within the length tolerance of
 * their centroid, such as the two sides of a zero-thickness sheet. These
 * are computed only by {@link #checkSheets}.
 * </ul>
 *
 * <p>A mesh that is closed, has no zero-area faces or zero-length edges, and
 * does not self-intersect is generally suitable for 3D printing and as input
 * to CSG operations.
 *
 * <p>Usage:
 * <pre>
 *    PolygonalMeshCheck check = new PolygonalMeshCheck();
 *    check.check (mesh, true); // check all, including self-intersections
 *    if (!check.isValid()) {
 *       check.printSummary (System.out);
 *    }
 * </pre>
 *
 * <p>All computations use the mesh's local vertex positions.
 */
public class PolygonalMeshCheck {

   /**
    * Default length tolerance, relative to the diagonal of the mesh's bounding
    * box.
    */
   public static final double DEFAULT_RELATIVE_TOL = 1e-10;

   private double myLengthTol = -1; // < 0 means automatic
   private double myEffectiveLengthTol = 0;

   private ArrayList<HalfEdge> myOpenEdges = new ArrayList<>();
   private ArrayList<HalfEdge> myNonManifoldEdges = new ArrayList<>();
   private ArrayList<Vertex3d> myNonManifoldVertices = new ArrayList<>();
   private ArrayList<Vertex3d> myIsolatedVertices = new ArrayList<>();
   private ArrayList<Face> myZeroAreaFaces = new ArrayList<>();
   private ArrayList<HalfEdge> myZeroLengthEdges = new ArrayList<>();
   private ArrayList<Face[]> mySelfIntersections = new ArrayList<>();
   private ArrayList<Face> mySelfIntersectingFaces = new ArrayList<>();
   private ArrayList<Face> mySheetFaces = new ArrayList<>();

   private boolean myTopologyChecked = false;
   private boolean myDegeneraciesChecked = false;
   private boolean mySelfIntersectionsChecked = false;
   private boolean mySheetsChecked = false;

   /**
    * Creates a new PolygonalMeshCheck.
    */
   public PolygonalMeshCheck() {
   }

   /**
    * Sets the length tolerance used to identify zero-length edges and
    * zero-area faces, and to decide whether faces are coplanar when checking
    * for self-intersections. A negative value (the default) causes the
    * tolerance to be set automatically to {@link #DEFAULT_RELATIVE_TOL} times
    * the diagonal of the mesh's bounding box.
    *
    * @param tol length tolerance
    */
   public void setLengthTol (double tol) {
      myLengthTol = tol;
   }

   /**
    * Queries the length tolerance. See {@link #setLengthTol}.
    *
    * @return length tolerance
    */
   public double getLengthTol() {
      return myLengthTol;
   }

   /**
    * Returns the length tolerance used by the most recent check, which is
    * computed automatically if {@link #getLengthTol} is negative.
    *
    * @return length tolerance used by the last check
    */
   public double getEffectiveLengthTol() {
      return myEffectiveLengthTol;
   }

   /**
    * Checks a mesh for everything except self-intersections.
    *
    * @param mesh mesh to check
    */
   public void check (PolygonalMesh mesh) {
      check (mesh, false);
   }

   /**
    * Checks a mesh for all defects, with self-intersections checked
    * optionally.
    *
    * @param mesh mesh to check
    * @param selfIntersections if {@code true}, check for self-intersections
    */
   public void check (PolygonalMesh mesh, boolean selfIntersections) {
      clear();
      updateLengthTol (mesh);
      doCheckTopology (mesh);
      doCheckDegeneracies (mesh);
      if (selfIntersections) {
         doCheckSelfIntersections (mesh);
      }
   }

   /**
    * Checks a mesh only for open edges, non-manifold edges and vertices, and
    * isolated vertices.
    *
    * @param mesh mesh to check
    */
   public void checkTopology (PolygonalMesh mesh) {
      clear();
      updateLengthTol (mesh);
      doCheckTopology (mesh);
   }

   /**
    * Checks a mesh only for zero-area faces, zero-length edges, and sheet
    * faces.
    *
    * @param mesh mesh to check
    */
   public void checkSheets (PolygonalMesh mesh) {
      clear();
      updateLengthTol (mesh);
      doCheckDegeneracies (mesh);
      doCheckSheets (mesh);
   }

   private void clear() {
      myOpenEdges.clear();
      myNonManifoldEdges.clear();
      myNonManifoldVertices.clear();
      myIsolatedVertices.clear();
      myZeroAreaFaces.clear();
      myZeroLengthEdges.clear();
      mySelfIntersections.clear();
      mySelfIntersectingFaces.clear();
      myTopologyChecked = false;
      myDegeneraciesChecked = false;
      mySelfIntersectionsChecked = false;
      mySheetFaces.clear();
      mySheetsChecked = false;
   }

   private void updateLengthTol (PolygonalMesh mesh) {
      if (myLengthTol >= 0) {
         myEffectiveLengthTol = myLengthTol;
      }
      else if (mesh.numVertices() > 0) {
         Point3d pmin = new Point3d();
         Point3d pmax = new Point3d();
         mesh.getLocalBounds (pmin, pmax);
         myEffectiveLengthTol = DEFAULT_RELATIVE_TOL*pmin.distance (pmax);
      }
      else {
         myEffectiveLengthTol = 0;
      }
   }

   // ---- topology ----

   private void doCheckTopology (PolygonalMesh mesh) {
      HashSet<Vertex3d> tails = new HashSet<>();
      HashSet<Vertex3d> nonManifoldVtxs = new HashSet<>();
      HashSet<Long> nonManifoldKeys = new HashSet<>();
      long nv = mesh.numVertices();

      for (Vertex3d vtx : mesh.getVertices()) {
         Iterator<HalfEdge> it = vtx.getIncidentHalfEdges();
         if (!it.hasNext()) {
            myIsolatedVertices.add (vtx);
            continue;
         }
         HalfEdge he0 = vtx.firstIncidentHalfEdge();
         boolean multipleEdges = false;
         int nume = 0;
         tails.clear();
         while (it.hasNext()) {
            HalfEdge he = it.next();
            if (!tails.add (he.tail)) {
               // more than one half-edge from this tail to vtx
               multipleEdges = true;
               int i0 = he.tail.getIndex();
               int i1 = vtx.getIndex();
               long key = Math.min(i0,i1)*nv + Math.max(i0,i1);
               if (nonManifoldKeys.add (key)) {
                  myNonManifoldEdges.add (he);
               }
               nonManifoldVtxs.add (he.tail);
               nonManifoldVtxs.add (vtx);
            }
            if (he.opposite == null) {
               myOpenEdges.add (he);
               he0 = he; // start fan traverse at a boundary edge
            }
            nume++;
         }
         if (!multipleEdges) {
            // traverse the fan, with cnt guarding against cycles that don't
            // pass through he0
            HalfEdge heNext = he0.next.opposite;
            int cnt = 1;
            while (heNext != null && heNext.head == vtx &&
                   heNext != he0 && cnt <= nume) {
               heNext = heNext.next.opposite;
               cnt++;
            }
            if (cnt != nume) {
               // some half edges can't be reached by traverse, so not a fan
               nonManifoldVtxs.add (vtx);
            }
         }
      }
      for (Vertex3d vtx : mesh.getVertices()) {
         // add in index order
         if (nonManifoldVtxs.contains (vtx)) {
            myNonManifoldVertices.add (vtx);
         }
      }
      myTopologyChecked = true;
   }

   // ---- zero-area faces and zero-length edges ----

   private void doCheckDegeneracies (PolygonalMesh mesh) {
      double tol = myEffectiveLengthTol;
      for (Face face : mesh.getFaces()) {
         double maxLen = 0;
         HalfEdge he0 = face.firstHalfEdge();
         HalfEdge he = he0;
         do {
            double len = he.length();
            maxLen = Math.max (maxLen, len);
            // report each edge once: either it is open, or it is the
            // half-edge whose head has the larger index
            if (len <= tol &&
                (he.opposite == null ||
                 he.head.getIndex() > he.tail.getIndex())) {
               myZeroLengthEdges.add (he);
            }
            he = he.next;
         }
         while (he != he0);
         if (2*face.computeArea() <= tol*maxLen) {
            myZeroAreaFaces.add (face);
         }
      }
      myDegeneraciesChecked = true;
   }

   // ---- sheets ----

   private void doCheckSheets (PolygonalMesh mesh) {
      double tol = myEffectiveLengthTol;
      int nf = mesh.numFaces();
      boolean[] zeroArea = new boolean[nf];
      for (Face face : myZeroAreaFaces) {
         zeroArea[face.getIndex()] = true;
      }
      BVTree bvt = mesh.getBVTree();
      mesh.updateFaceNormals();
      RigidTransform3d TMW =
         (mesh.meshToWorldIsIdentity() ? null : mesh.getMeshToWorld());
      ArrayList<BVNode> nodes = new ArrayList<>();
      Point3d c = new Point3d();
      Point3d cw = new Point3d();
      Point3d near = new Point3d();
      for (int i=0; i<nf; i++) {
         if (zeroArea[i]) {
            continue;
         }
         Face f = mesh.getFace(i);
         f.computeCentroid (c);
         cw.set (c);
         if (TMW != null) {
            cw.transform (TMW);
         }
         nodes.clear();
         bvt.intersectSphere (nodes, cw, tol);
         boolean found = false;
         for (BVNode node : nodes) {
            for (Boundable b : node.getElements()) {
               Face g = (Face)b;
               if (g != f && !zeroArea[g.getIndex()] &&
                   g.getNormal().dot (f.getNormal()) < -0.999) {
                  g.nearestPoint (near, c);
                  if (near.distance (c) < tol) {
                     found = true;
                  }
               }
            }
         }
         if (found) {
            mySheetFaces.add (f);
         }
      }
      mySheetsChecked = true;
   }

   // ---- self-intersections ----

   private void doCheckSelfIntersections (PolygonalMesh mesh) {
      double tol = myEffectiveLengthTol;
      BVTree bvh = mesh.getBVTree();
      ArrayList<BVNode> nodes1 = new ArrayList<>();
      ArrayList<BVNode> nodes2 = new ArrayList<>();
      bvh.intersectTree (nodes1, nodes2, bvh, new RigidTransform3d());

      // fan triangles of each face, with degenerate triangles removed
      ArrayList<ArrayList<Vertex3d[]>> faceTris = new ArrayList<>();
      for (Face face : mesh.getFaces()) {
         ArrayList<Vertex3d[]> tris = new ArrayList<>();
         int nv = face.numVertices();
         for (int k=1; k<nv-1; k++) {
            Vertex3d[] tri = new Vertex3d[] {
               face.getVertex(0), face.getVertex(k), face.getVertex(k+1) };
            if (!isDegenerate (tri, tol)) {
               tris.add (tri);
            }
         }
         faceTris.add (tris);
      }

      HashSet<Long> tested = new HashSet<>();
      HashSet<Face> isectFaces = new HashSet<>();
      long nf = mesh.numFaces();
      for (int i=0; i<nodes1.size(); i++) {
         Boundable[] elems1 = nodes1.get(i).getElements();
         Boundable[] elems2 = nodes2.get(i).getElements();
         for (Boundable b1 : elems1) {
            if (!(b1 instanceof Face)) {
               continue;
            }
            Face f1 = (Face)b1;
            for (Boundable b2 : elems2) {
               if (!(b2 instanceof Face) || b2 == b1) {
                  continue;
               }
               Face f2 = (Face)b2;
               int i1 = f1.getIndex();
               int i2 = f2.getIndex();
               Face fa = (i1 < i2 ? f1 : f2);
               Face fb = (i1 < i2 ? f2 : f1);
               long key = fa.getIndex()*nf + fb.getIndex();
               if (!tested.add (key)) {
                  continue;
               }
               if (facesIntersect (
                      faceTris.get(fa.getIndex()),
                      faceTris.get(fb.getIndex()), tol)) {
                  mySelfIntersections.add (new Face[] { fa, fb });
                  isectFaces.add (fa);
                  isectFaces.add (fb);
               }
            }
         }
      }
      Collections.sort (
         mySelfIntersections,
         (p, q) -> (p[0].getIndex() != q[0].getIndex() ?
                    Integer.compare (p[0].getIndex(), q[0].getIndex()) :
                    Integer.compare (p[1].getIndex(), q[1].getIndex())));
      for (Face face : mesh.getFaces()) {
         if (isectFaces.contains (face)) {
            mySelfIntersectingFaces.add (face);
         }
      }
      mySelfIntersectionsChecked = true;
   }

   private static boolean isDegenerate (Vertex3d[] tri, double tol) {
      Point3d p0 = tri[0].getPosition();
      Point3d p1 = tri[1].getPosition();
      Point3d p2 = tri[2].getPosition();
      double maxLen = Math.max (
         p0.distance(p1), Math.max (p1.distance(p2), p2.distance(p0)));
      Vector3d e1 = new Vector3d();
      Vector3d e2 = new Vector3d();
      Vector3d nrm = new Vector3d();
      e1.sub (p1, p0);
      e2.sub (p2, p0);
      nrm.cross (e1, e2);
      return maxLen == 0 || nrm.norm() <= tol*maxLen;
   }

   private static boolean facesIntersect (
      ArrayList<Vertex3d[]> tris1, ArrayList<Vertex3d[]> tris2, double tol) {
      for (Vertex3d[] t1 : tris1) {
         for (Vertex3d[] t2 : tris2) {
            if (trianglesIntersect (t1, t2, tol)) {
               return true;
            }
         }
      }
      return false;
   }

   private static Point3d[] positions (Vertex3d[] tri) {
      return new Point3d[] {
         tri[0].getPosition(), tri[1].getPosition(), tri[2].getPosition() };
   }

   private static Vector3d normal (Point3d[] t) {
      Vector3d e1 = new Vector3d();
      Vector3d e2 = new Vector3d();
      Vector3d nrm = new Vector3d();
      e1.sub (t[1], t[0]);
      e2.sub (t[2], t[0]);
      nrm.cross (e1, e2);
      return nrm;
   }

   private static double maxEdgeLength (Point3d[] t) {
      return Math.max (
         t[0].distance(t[1]), Math.max (t[1].distance(t[2]),
                                        t[2].distance(t[0])));
   }

   /**
    * Returns the maximum distance of the points of t from the plane through
    * p with unit normal nrm.
    */
   private static double maxPlaneDistance (
      Point3d[] t, Point3d p, Vector3d nrm) {
      double dmax = 0;
      Vector3d del = new Vector3d();
      for (Point3d q : t) {
         del.sub (q, p);
         dmax = Math.max (dmax, Math.abs (nrm.dot (del)));
      }
      return dmax;
   }

   /**
    * Determines if two non-degenerate triangles intersect at points other
    * than those of their shared vertices and edges. Coplanar triangles are
    * considered to intersect only if their overlap has a non-zero area.
    */
   static boolean trianglesIntersect (
      Vertex3d[] tri1, Vertex3d[] tri2, double tol) {

      // find shared vertices
      int nshared = 0;
      int s1 = -1; // index in tri1 of a shared vertex
      int s2 = -1; // index in tri2 of a shared vertex
      for (int i=0; i<3; i++) {
         for (int j=0; j<3; j++) {
            if (tri1[i] == tri2[j]) {
               nshared++;
               s1 = i;
               s2 = j;
            }
         }
      }
      if (nshared == 3) {
         return true; // coincident triangles
      }
      Point3d[] t1 = positions (tri1);
      Point3d[] t2 = positions (tri2);
      Vector3d n1 = normal (t1);
      Vector3d n2 = normal (t2);
      n1.normalize();
      n2.normalize();
      boolean coplanar =
         (maxPlaneDistance (t2, t1[0], n1) <= tol &&
          maxPlaneDistance (t1, t2[0], n2) <= tol);
      if (!coplanar && nshared == 1) {
         Vector3d dir = new Vector3d();
         dir.cross (n1, n2);
         if (dir.norm() <= 1e-12) {
            coplanar = true; // parallel planes through a common point
         }
         else {
            return sharedVertexOverlap (t1, s1, t2, s2, dir, tol);
         }
      }
      if (coplanar) {
         return coplanarOverlap (t1, t2, n1, tol);
      }
      else if (nshared == 2) {
         // non-coplanar triangles sharing an edge meet only along it
         return false;
      }
      else {
         for (int k=0; k<3; k++) {
            if (segmentMeetsTriangle (t1[k], t1[(k+1)%3], t2, n2, tol) ||
                segmentMeetsTriangle (t2[k], t2[(k+1)%3], t1, n1, tol)) {
               return true;
            }
         }
         return false;
      }
   }

   /**
    * For triangles t1 and t2 that share a vertex, and whose planes are not
    * parallel and intersect along a line with direction dir, determines if
    * the triangles overlap along that line beyond the shared vertex. Each
    * triangle meets the line in a segment that starts at the shared vertex.
    */
   private static boolean sharedVertexOverlap (
      Point3d[] t1, int s1, Point3d[] t2, int s2, Vector3d dir, double tol) {
      double ext1 = lineExtent (t1, s1, dir);
      double ext2 = lineExtent (t2, s2, dir);
      if (ext1*ext2 <= 0) {
         return false;
      }
      double len = Math.min (Math.abs(ext1), Math.abs(ext2))*dir.norm();
      return len > tol;
   }

   /**
    * Returns the parameter t such that v + t dir, with v = tri[s], is the
    * far end of the segment in which the triangle meets the line through v
    * with direction dir, which is assumed to lie in the triangle's plane.
    * Returns 0 if the triangle meets the line only at v.
    */
   private static double lineExtent (Point3d[] tri, int s, Vector3d dir) {
      Point3d v = tri[s];
      Vector3d e1 = new Vector3d();
      Vector3d e2 = new Vector3d();
      Vector3d nrm = new Vector3d();
      Vector3d tmp = new Vector3d();
      e1.sub (tri[(s+1)%3], v);
      e2.sub (tri[(s+2)%3], v);
      nrm.cross (e1, e2);
      double nsqr = nrm.normSquared();
      // dir = a e1 + b e2
      tmp.cross (dir, e2);
      double a = tmp.dot (nrm)/nsqr;
      tmp.cross (e1, dir);
      double b = tmp.dot (nrm)/nsqr;
      double eps = 1e-12*(Math.abs(a) + Math.abs(b));
      if (a >= -eps && b >= -eps && a+b > 0) {
         return 1/(a+b);
      }
      else if (a <= eps && b <= eps && a+b < 0) {
         return 1/(a+b);
      }
      else {
         return 0;
      }
   }

   /**
    * Determines if coplanar triangles t1 and t2, where n1 is the unit normal
    * of t1, overlap with a non-zero area.
    */
   private static boolean coplanarOverlap (
      Point3d[] t1, Point3d[] t2, Vector3d n1, double tol) {
      Vector3d u = new Vector3d();
      Vector3d w = new Vector3d();
      u.perpendicular (n1);
      u.normalize();
      w.cross (n1, u);
      ArrayList<double[]> poly = new ArrayList<>();
      ArrayList<double[]> clip = new ArrayList<>();
      for (int k=0; k<3; k++) {
         poly.add (new double[] { u.dot(t2[k]), w.dot(t2[k]) });
         clip.add (new double[] { u.dot(t1[k]), w.dot(t1[k]) });
      }
      if (signedArea (poly) < 0) {
         Collections.reverse (poly);
      }
      if (signedArea (clip) < 0) {
         Collections.reverse (clip);
      }
      for (int k=0; k<3 && poly.size() > 0; k++) {
         poly = clipPolygon (poly, clip.get(k), clip.get((k+1)%3));
      }
      if (poly.size() < 3) {
         return false;
      }
      double maxLen = Math.max (maxEdgeLength (t1), maxEdgeLength (t2));
      return Math.abs (signedArea (poly)) > tol*maxLen;
   }

   private static double signedArea (ArrayList<double[]> poly) {
      double a = 0;
      for (int i=0; i<poly.size(); i++) {
         double[] p = poly.get(i);
         double[] q = poly.get((i+1)%poly.size());
         a += p[0]*q[1] - q[0]*p[1];
      }
      return a/2;
   }

   /**
    * Clips a polygon to the left half-plane of the directed line a-b.
    */
   private static ArrayList<double[]> clipPolygon (
      ArrayList<double[]> poly, double[] a, double[] b) {
      ArrayList<double[]> out = new ArrayList<>();
      int n = poly.size();
      for (int i=0; i<n; i++) {
         double[] p = poly.get(i);
         double[] q = poly.get((i+1)%n);
         double sp = (b[0]-a[0])*(p[1]-a[1]) - (b[1]-a[1])*(p[0]-a[0]);
         double sq = (b[0]-a[0])*(q[1]-a[1]) - (b[1]-a[1])*(q[0]-a[0]);
         if (sp >= 0) {
            out.add (p);
         }
         if ((sp >= 0) != (sq >= 0)) {
            double s = sp/(sp-sq);
            out.add (new double[] {
                  p[0] + s*(q[0]-p[0]), p[1] + s*(q[1]-p[1]) });
         }
      }
      return out;
   }

   /**
    * Determines if the segment a-b meets the (closed) triangle t with unit
    * normal nrm, to within the tolerance tol.
    */
   private static boolean segmentMeetsTriangle (
      Point3d a, Point3d b, Point3d[] t, Vector3d nrm, double tol) {
      Vector3d del = new Vector3d();
      del.sub (a, t[0]);
      double sa = nrm.dot (del);
      del.sub (b, t[0]);
      double sb = nrm.dot (del);
      if ((sa > tol && sb > tol) || (sa < -tol && sb < -tol)) {
         return false;
      }
      if (Math.abs(sa) <= tol && Math.abs(sb) <= tol) {
         // segment lies in the triangle's plane
         return pointInTriangle (a, t, nrm, tol) ||
            pointInTriangle (b, t, nrm, tol) ||
            segmentCrossesEdges (a, b, t, nrm, tol);
      }
      double s = (sa == sb ? 0 : sa/(sa-sb));
      s = Math.max (0, Math.min (1, s));
      Point3d p = new Point3d();
      p.combine (1-s, a, s, b);
      return pointInTriangle (p, t, nrm, tol);
   }

   /**
    * Determines if a point p, assumed to lie in the plane of triangle t,
    * lies inside t or within tol of its boundary.
    */
   private static boolean pointInTriangle (
      Point3d p, Point3d[] t, Vector3d nrm, double tol) {
      Vector3d e = new Vector3d();
      Vector3d del = new Vector3d();
      Vector3d c = new Vector3d();
      for (int k=0; k<3; k++) {
         e.sub (t[(k+1)%3], t[k]);
         del.sub (p, t[k]);
         c.cross (e, del);
         if (c.dot (nrm) < -tol*e.norm()) {
            return false;
         }
      }
      return true;
   }

   /**
    * Determines if the segment a-b, assumed to lie in the plane of triangle
    * t, meets any of the triangle's edges.
    */
   private static boolean segmentCrossesEdges (
      Point3d a, Point3d b, Point3d[] t, Vector3d nrm, double tol) {
      for (int k=0; k<3; k++) {
         if (segmentsMeet (a, b, t[k], t[(k+1)%3], nrm, tol)) {
            return true;
         }
      }
      return false;
   }

   /**
    * Determines if coplanar segments p0-p1 and q0-q1, lying in a plane with
    * unit normal nrm, meet to within the tolerance tol.
    */
   private static boolean segmentsMeet (
      Point3d p0, Point3d p1, Point3d q0, Point3d q1,
      Vector3d nrm, double tol) {
      double lp = p0.distance (p1);
      double lq = q0.distance (q1);
      double o1 = orient (p0, p1, q0, nrm);
      double o2 = orient (p0, p1, q1, nrm);
      double o3 = orient (q0, q1, p0, nrm);
      double o4 = orient (q0, q1, p1, nrm);
      double tp = tol*lp;
      double tq = tol*lq;
      if ((o1 > tp && o2 > tp) || (o1 < -tp && o2 < -tp)) {
         return false;
      }
      if ((o3 > tq && o4 > tq) || (o3 < -tq && o4 < -tq)) {
         return false;
      }
      if (Math.abs(o1) <= tp && Math.abs(o2) <= tp) {
         // collinear: check for overlap of the projections
         Vector3d d = new Vector3d();
         d.sub (p1, p0);
         double dd = d.dot (d);
         Vector3d del = new Vector3d();
         del.sub (q0, p0);
         double s0 = d.dot (del)/dd;
         del.sub (q1, p0);
         double s1 = d.dot (del)/dd;
         double eps = tol/Math.sqrt(dd);
         return Math.max (s0, s1) >= -eps && Math.min (s0, s1) <= 1+eps;
      }
      return true;
   }

   private static double orient (
      Point3d a, Point3d b, Point3d c, Vector3d nrm) {
      Vector3d ab = new Vector3d();
      Vector3d ac = new Vector3d();
      Vector3d x = new Vector3d();
      ab.sub (b, a);
      ac.sub (c, a);
      x.cross (ab, ac);
      return x.dot (nrm);
   }

   // ---- results ----

   /**
    * Returns the open edges found by the last check, each represented by its
    * single half-edge.
    *
    * @return open edges (should not be modified)
    */
   public ArrayList<HalfEdge> getOpenEdges() {
      return myOpenEdges;
   }

   /**
    * Returns the non-manifold edges found by the last check, each
    * represented by one of its half-edges.
    *
    * @return non-manifold edges (should not be modified)
    */
   public ArrayList<HalfEdge> getNonManifoldEdges() {
      return myNonManifoldEdges;
   }

   /**
    * Returns the non-manifold vertices found by the last check.
    *
    * @return non-manifold vertices (should not be modified)
    */
   public ArrayList<Vertex3d> getNonManifoldVertices() {
      return myNonManifoldVertices;
   }

   /**
    * Returns the isolated vertices found by the last check.
    *
    * @return isolated vertices (should not be modified)
    */
   public ArrayList<Vertex3d> getIsolatedVertices() {
      return myIsolatedVertices;
   }

   /**
    * Returns the zero-area faces found by the last check. Empty if the last
    * check was {@link #checkTopology}.
    *
    * @return zero-area faces (should not be modified)
    */
   public ArrayList<Face> getZeroAreaFaces() {
      return myZeroAreaFaces;
   }

   /**
    * Returns the zero-length edges found by the last check, each represented
    * by one of its half-edges. Empty if the last check was {@link
    * #checkTopology}.
    *
    * @return zero-length edges (should not be modified)
    */
   public ArrayList<HalfEdge> getZeroLengthEdges() {
      return myZeroLengthEdges;
   }

   /**
    * Returns the pairs of self-intersecting faces found by the last check,
    * with the lower-indexed face first. Empty if self-intersections were not
    * checked.
    *
    * <p>Faces are tested as fans of triangles about their first vertex, and
    * zero-area triangles are ignored (they are reported as zero-area faces
    * instead). Coplanar faces are considered to intersect only if they
    * overlap with a non-zero area.
    *
    * @return self-intersecting face pairs (should not be modified)
    */
   public ArrayList<Face[]> getSelfIntersections() {
      return mySelfIntersections;
   }

   /**
    * Returns all faces involved in the self-intersections found by the last
    * check, ordered by index.
    *
    * @return self-intersecting faces (should not be modified)
    */
   public ArrayList<Face> getSelfIntersectingFaces() {
      return mySelfIntersectingFaces;
   }

   /**
    * Returns the sheet faces found by the last check, ordered by index.
    * Empty unless the last check was {@link #checkSheets}.
    *
    * @return sheet faces (should not be modified)
    */
   public ArrayList<Face> getSheetFaces() {
      return mySheetFaces;
   }

   /**
    * Queries whether the last check included sheet faces.
    *
    * @return {@code true} if sheet faces were checked
    */
   public boolean sheetsChecked() {
      return mySheetsChecked;
   }

   /**
    * Queries whether the last check included self-intersections.
    *
    * @return {@code true} if self-intersections were checked
    */
   public boolean selfIntersectionsChecked() {
      return mySelfIntersectionsChecked;
   }

   /**
    * Queries whether the last check included zero-area faces and zero-length
    * edges.
    *
    * @return {@code true} if zero-area faces and edges were checked
    */
   public boolean degeneraciesChecked() {
      return myDegeneraciesChecked;
   }

   /**
    * Queries whether the last check found that the mesh is manifold, with no
    * non-manifold edges or vertices and no isolated vertices.
    *
    * @return {@code true} if the mesh is manifold
    */
   public boolean isManifold() {
      return (myNonManifoldEdges.size() == 0 &&
              myNonManifoldVertices.size() == 0 &&
              myIsolatedVertices.size() == 0);
   }

   /**
    * Queries whether the last check found that the mesh is closed, meaning
    * that it is manifold with no open edges.
    *
    * @return {@code true} if the mesh is closed
    */
   public boolean isClosed() {
      return myOpenEdges.size() == 0 && isManifold();
   }

   /**
    * Queries whether the last check found that the mesh is watertight,
    * meaning that it has no open edges, non-manifold edges or isolated
    * vertices, but possibly has non-manifold vertices.
    *
    * @return {@code true} if the mesh is watertight
    */
   public boolean isWatertight() {
      return (myOpenEdges.size() == 0 &&
              myNonManifoldEdges.size() == 0 &&
              myIsolatedVertices.size() == 0);
   }

   /**
    * Queries whether the last check found no defects: the mesh is closed,
    * and has no zero-area faces, zero-length edges, self-intersections, or
    * sheet faces.
    * Defects not checked for are not taken into account.
    *
    * @return {@code true} if no defects were found
    */
   public boolean isValid() {
      return (isClosed() &&
              myZeroAreaFaces.size() == 0 &&
              myZeroLengthEdges.size() == 0 &&
              mySelfIntersections.size() == 0 &&
              mySheetFaces.size() == 0);
   }

   /**
    * Prints the defects found by the last check, as selected by the flags
    * in {@code printCode}, which may contain {@link
    * PolygonalMesh#NON_MANIFOLD_EDGES}, {@link
    * PolygonalMesh#NON_MANIFOLD_VERTICES}, {@link PolygonalMesh#OPEN_EDGES}
    * and {@link PolygonalMesh#ISOLATED_VERTICES}. Zero-area faces,
    * zero-length edges and self-intersections are printed by {@link
    * #printSummary}.
    *
    * @param ps print stream for the output
    * @param printCode flags selecting what to print
    */
   public void printTopologyDefects (PrintStream ps, int printCode) {
      if ((printCode & PolygonalMesh.NON_MANIFOLD_EDGES) != 0) {
         for (HalfEdge he : myNonManifoldEdges) {
            ps.println (
               "Multiple edges between "+he.head.getIndex()+
               " and "+he.tail.getIndex());
         }
      }
      if ((printCode & PolygonalMesh.OPEN_EDGES) != 0) {
         for (HalfEdge he : myOpenEdges) {
            ps.println (
               "Edge "+he.vertexStr()+
               " is open (face "+he.getFace().getIndex()+")");
         }
      }
      if ((printCode & PolygonalMesh.NON_MANIFOLD_VERTICES) != 0) {
         for (Vertex3d vtx : myNonManifoldVertices) {
            ps.println ("Vertex "+vtx.getIndex()+" is non-manifold");
         }
      }
      if ((printCode & PolygonalMesh.ISOLATED_VERTICES) != 0) {
         for (Vertex3d vtx : myIsolatedVertices) {
            ps.println ("Vertex "+vtx.getIndex()+" is isolated");
         }
      }
   }

   /**
    * Prints the number of each kind of defect found by the last check.
    *
    * @param ps print stream for the output
    */
   public void printSummary (PrintStream ps) {
      ps.println ("open edges:            " + myOpenEdges.size());
      ps.println ("non-manifold edges:    " + myNonManifoldEdges.size());
      ps.println ("non-manifold vertices: " + myNonManifoldVertices.size());
      ps.println ("isolated vertices:     " + myIsolatedVertices.size());
      if (myDegeneraciesChecked) {
         ps.println ("zero-area faces:       " + myZeroAreaFaces.size());
         ps.println ("zero-length edges:     " + myZeroLengthEdges.size());
      }
      if (mySelfIntersectionsChecked) {
         ps.println ("self-intersections:    " + mySelfIntersections.size());
      }
      if (mySheetsChecked) {
         ps.println ("sheet faces:           " + mySheetFaces.size());
      }
   }
}
