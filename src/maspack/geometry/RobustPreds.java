/**
 * Copyright (c) 2014, by the Authors: Andrew Larkin (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import maspack.collision.IntersectionPoint;
import maspack.fileutil.NativeLibraryManager;
import java.math.BigDecimal;

import maspack.matrix.Point3d;
import maspack.matrix.Vector2d;
import maspack.matrix.Vector3d;

/**
 * A set of utility methods for robust intersection queries involving line
 * segments and faces.
 *
 * <p>In general, the methods will first perform the query using regular
 * double-precision arithmetic. If this is insufficient to yield a correct
 * answer, the query is reevaluated using "robust" predicates involving
 * adaptive precision arithmetic (Jonathan Shewchuck, "Adaptive precision
 * floating-point arithmetic and fast robust geometric predicates", Discrete
 * {@code &} Computational Geometry, 1997).
 *
 * <p>If the computation is <i>exactly</i> degenerate (i.e., an edge exactly
 * intersects a triangle vertex or edge, then a whether or not an intersection
 * occurs is determined using tie-breaking rules as described in Edelsbrunner
 * and Peter, "Simulation of simplicity: a technique to cope with degenerate
 * cases in geometric algorithms", ACM Transactions on Graphics, 1990, and as
 * implemented by Aftosmis et al., "Robust and efficient Cartesian mesh
 * generation for component-based geometry", AIAA journal, 1998. These
 * tie-breaking rules require assigning unique indices to all primitive
 * vertices, and making sure that these remain the same across all the
 * calculations. In cases where all queries involve triangles and faces from
 * two triangular meshes, we can determine such unique indices using the
 * mesh-specific vertex indices. For the vertices on the first mesh, we use
 * mesh indices verbatim, while for the second mesh we use the mesh indices
 * <i>plus</i> the number of vertices on the first mesh.
 * 
 * <p>The robust predicates used by this class are supported using
 * a native code library.
 */
public class RobustPreds {
   private static boolean nativeSupportLoaded = false;

   private static double DOUBLE_PREC = 2e-16;
   private static double ORIENT_EPS = (7+56*DOUBLE_PREC)*DOUBLE_PREC;

   /**
    * segment and triangle intersect
    */
   static public final int INTERSECTS = 0x01;
   /**
    * tail segment point is outside the (counterclockwise) triangle, according to
    * tie-breaking rules
    */
   static public final int TAIL_OUTSIDE = 0x02;
   /**
    * tail segment point is on the triangle plane, according to exact arithmetic
    */
   static public final int TAIL_ON_TRIANGLE = 0x04;
   /**
    * head segment point is on the triangle plane, according to exact arithmetic
    */
   static public final int HEAD_ON_TRIANGLE = 0x08;   
   /**
    * triangle edge 01 is on the segment, according to exact arithmetic
    */
   static public final int E01_ON_SEGMENT = 0x10;
   /**
    * triangle edge 12 is on the segment, according to exact arithmetic
    */
   static public final int E12_ON_SEGMENT = 0x20;
   /**
    * triangle edge 20 is on the segment, according to exact arithmetic
    */
   static public final int E20_ON_SEGMENT = 0x40;

   /**
    * triangle vertex 0 is on the segment, according to exact arithmetic
    */
   static public final int V0_ON_SEGMENT = (E20_ON_SEGMENT|E01_ON_SEGMENT);
   /**
    * triangle vertex 1 is on the segment, according to exact arithmetic
    */
   static public final int V1_ON_SEGMENT = (E01_ON_SEGMENT|E12_ON_SEGMENT);
   /**
    * triangle vertex 2 is on the segment, according to exact arithmetic
    */
   static public final int V2_ON_SEGMENT = (E12_ON_SEGMENT|E20_ON_SEGMENT);
   
   static public final int DEGENERACY_MASK = 0x78; 

   private static native int jniInit (Point3d p);

   static native int jniOrient3d (
      int i0, double p0x, double p0y, double p0z,
      int i1, double p1x, double p1y, double p1z,
      int i2, double p2x, double p2y, double p2z,
      int i3, double p3x, double p3y, double p3z);

   static native int jniIntersectSegmentTriangle (
      int is0, double s0x, double s0y, double s0z,
      int is1, double s1x, double s1y, double s1z,
      int it0, double t0x, double t0y, double t0z,
      int it1, double t1x, double t1y, double t1z,
      int it2, double t2x, double t2y, double t2z, Point3d p);

   static native int jniClosestIntersection (
      double ax, double ay, double az, double bx, double by, double bz,
      double c0x, double c0y, double c0z, double c1x, double c1y, double c1z,
      double c2x, double c2y, double c2z, double d0x, double d0y, double d0z,
      double d1x, double d1y, double d1z, double d2x, double d2y, double d2z);

   static void initialize() {
      // try loading in the native code
      try {
         NativeLibraryManager.load ("RobustPreds.1.1");
         nativeSupportLoaded = true;
         jniInit (new Point3d()); // cache the x,y,z fieldIDs
      }
      catch (UnsatisfiedLinkError e) {
         System.out.println (
            "err=" + e.getMessage() + " java.library.path=" +
            System.getProperty ("java.library.path"));
         throw new UnsupportedOperationException (
            "Can't load native library \"RobustPreds\".  java.library.path=" +
            System.getProperty ("java.library.path"));
      }
   }

   private static boolean isInitialized() {
      return nativeSupportLoaded;
   }

   /**
    * Returns <code>true</code> if v3 is "below", or "inside" the plane formed
    * by the counterclockwise triangle v0, v1, v2.
    *
    * <p>The computation first performs a quick numeric calculation to see if
    * the intersection can be determined within regular double precision
    * tolerances. If it cannot, then a more detailed calculation is performed
    * using robust predicates.
    *
    * <p>If tie-breaking is needed, then this is done using "Simulation of
    * Simplicity", as described in the class header, by assigning unique
    * indices to each vertex based on their underlying mesh indices. If the
    * meshes are different, then if <code>v3OnMesh0</code> is
    * <code>true</code>, we increment the triangle vertex indices by the number
    * of vertices on the v3 mesh, while if it is <code>false</code> we
    * increment the v3 vertex index by the number of vertices on the triangle
    * mesh.
    * 
    * @param v0 first triangle vertex
    * @param v1 second triangle vertex
    * @param v2 third vertex
    * @param v3 vertex to test
    * @param v3OnMesh0 used to determine vertex indices for tie-breaking,
    * as described above
    * @param worldCoords if <code>true</code>, computes the intersection in
    * world coordinates. Otherwise, mesh local coordinates are used.
    * @return <code>true</code> if v3 is inside the triangle
    */
   public static boolean orient3d (
      Vertex3d v0, Vertex3d v1, Vertex3d v2, Vertex3d v3, 
      boolean v3OnMesh0, boolean worldCoords) {

      Point3d p0, p1, p2, p3;

      if (worldCoords) {
         p0 = getWorldPoint(v0);
         p1 = getWorldPoint(v1);
         p2 = getWorldPoint(v2);
         p3 = getWorldPoint(v3);
      }
      else {
         p0 = v0.pnt;
         p1 = v1.pnt;
         p2 = v2.pnt;
         p3 = v3.pnt;
      }

      int i0 = v0.getIndex();
      int i1 = v1.getIndex();
      int i2 = v2.getIndex();
      int i3 = v3.getIndex();
      if (v0.getMesh() != v3.getMesh()) {
         if (v3OnMesh0) {
            int numv = v3.getMesh().numVertices();
            i0 += numv;
            i1 += numv;
            i2 += numv;
         }
         else {
            i3 += v0.getMesh().numVertices();
         }
      }

      if (!nativeSupportLoaded) {
         initialize();
      }
      int result =
         jniOrient3d (
            i0, p0.x, p0.y, p0.z, i1, p1.x, p1.y, p1.z,
            i2, p2.x, p2.y, p2.z, i3, p3.x, p3.y, p3.z);
      //System.out.println("Current CW: " + jniGetCW() );
      if (result < 0)
         throw new RuntimeException ("RobustPreds failed with rc=" + result);
      return result == 1;
   }

   /**
    * For debugging - prints out arguments sent to jniIntersectSegmentTriangle().
    */
   public static void printIntersectEdgeFace (
      HalfEdge edge, Face face, boolean edgeOnMesh0) {
      // if (!edge.isPrimary()) throw new RuntimeException("non-primary edge");
      Vertex3d seg0, seg1, tri0, tri1, tri2;

      Point3d ps0 = new Point3d();
      Point3d ps1 = new Point3d();
      Point3d pt0 = new Point3d();
      Point3d pt1 = new Point3d();
      Point3d pt2 = new Point3d();

      seg0 = edge.tail;
      seg0.getWorldPoint(ps0);
      seg1 = edge.head;
      seg1.getWorldPoint(ps1);
      HalfEdge e = face.firstHalfEdge();
      tri0 = e.tail;
      tri0.getWorldPoint(pt0);
      tri1 = e.head;
      tri1.getWorldPoint(pt1);
      e = e.getNext();
      tri2 = e.head;
      tri2.getWorldPoint(pt2);
      if (!nativeSupportLoaded) {
         initialize();
      }

      int is0 = seg0.getIndex();
      int is1 = seg1.getIndex();
      int it0 = tri0.getIndex();
      int it1 = tri1.getIndex();
      int it2 = tri2.getIndex();
      
      if (edgeOnMesh0) {
         int numv0 = seg0.getMesh().numVertices();
         it0 += numv0;
         it1 += numv0;
         it2 += numv0;
      }
      else {
         int numv0 = tri0.getMesh().numVertices();
         is0 += numv0;
         is1 += numv0;
      }

      System.out.println (is0 + " " + ps0);
      System.out.println (is1 + " " + ps1);
      System.out.println (it0 + " " + pt0);
      System.out.println (it1 + " " + pt1);
      System.out.println (it2 + " " + pt2);
   }

   /**
    * Assuming that <code>faceC</code> and <code>faceD</code> both intersect
    * <code>edge</code>, determines which intersection point comes irst.
    * Specifically, let c and d be the intersection of <code>faceC</code> and
    * <code>faceD</code> with <code>edge</code>. Then this method returns: 1 if
    * d is closer to the edge's tail, -1 if c is closer to the edge's tail, and
    * 0 if they are equidistant. This method uses adaptive arithmetic to
    * determine an exact solution.

    * @param faceC first face to test
    * @param edge edge to tect
    * @param faceD second face to test
    * @return 1, 0, or -1 if faceD is closer, equidistant, or farther
    * from the edge's tail
    */
   public static int closestIntersection (
      Face faceC, HalfEdge edge, Face faceD) {
      Point3d a = edge.tail.getWorldPoint();
      Point3d b = edge.head.getWorldPoint();

      HalfEdge e = faceC.firstHalfEdge();
      Point3d c0 = e.tail.getWorldPoint();
      Point3d c1 = e.head.getWorldPoint();
      e = e.getNext();
      Point3d c2 = e.head.getWorldPoint();

      e = faceD.firstHalfEdge();
      Point3d d0 = e.tail.getWorldPoint();
      Point3d d1 = e.head.getWorldPoint();
      e = e.getNext();
      Point3d d2 = e.head.getWorldPoint();

      if (!nativeSupportLoaded) {
         initialize();
      }
      
      int result =
         jniClosestIntersection (
            a.x, a.y, a.z, b.x, b.y, b.z, c0.x, c0.y, c0.z, c1.x, c1.y, c1.z,
            c2.x, c2.y, c2.z, d0.x, d0.y, d0.z, d1.x, d1.y, d1.z, d2.x, d2.y,
            d2.z);
      //System.out.println("Current CW: " + jniGetCW() );
      if (result < -1)
         throw new RuntimeException (
            "error in jni closestIntersection predicate: " + result);
      return result;
   }


   /**
    * Returns the world position of v. Callers must not modify the result,
    * which is v.pnt itself if the mesh-to-world transform is the identity.
    */
   private static Point3d getWorldPoint (Vertex3d v) {
      return v.getWorldPoint();
   }
   
   /**
    * Returns {@code true} if the bounding boxes of the segment (pt, ph) and
    * the triangle (p0, p1, p2) are strictly disjoint. The comparisons are
    * exact.
    */
   private static boolean segmentTriangleBoxesDisjoint (
      Point3d pt, Point3d ph, Point3d p0, Point3d p1, Point3d p2) {
      return (disjoint (pt.x, ph.x, p0.x, p1.x, p2.x) ||
              disjoint (pt.y, ph.y, p0.y, p1.y, p2.y) ||
              disjoint (pt.z, ph.z, p0.z, p1.z, p2.z));
   }

   private static boolean disjoint (
      double s0, double s1, double t0, double t1, double t2) {
      double smin, smax;
      if (s0 < s1) {
         smin = s0; smax = s1;
      }
      else {
         smin = s1; smax = s0;
      }
      return ((smin > t0 && smin > t1 && smin > t2) ||
              (smax < t0 && smax < t1 && smax < t2));
   }

   /**
    * Returns {@code true} if the bounding boxes of triangles A and B are
    * strictly disjoint, in which case they cannot intersect, even with
    * symbolic perturbation. Points are given as for {@link
    * #triangleOnOneSideFast}. The comparisons are exact.
    *
    * @param ca coordinates for triangle A
    * @param pa0 offset of the first point of A
    * @param pa1 offset of the second point of A
    * @param pa2 offset of the third point of A
    * @param cb coordinates for triangle B
    * @param qb0 offset of the first point of B
    * @param qb1 offset of the second point of B
    * @param qb2 offset of the third point of B
    * @return {@code true} if the bounding boxes are strictly disjoint
    */
   public static boolean triangleBoxesDisjoint (
      double[] ca, int pa0, int pa1, int pa2,
      double[] cb, int qb0, int qb1, int qb2) {
      for (int j=0; j<3; j++) {
         double a0 = ca[pa0+j], a1 = ca[pa1+j], a2 = ca[pa2+j];
         double b0 = cb[qb0+j], b1 = cb[qb1+j], b2 = cb[qb2+j];
         double amin = Math.min (a0, Math.min (a1, a2));
         double amax = Math.max (a0, Math.max (a1, a2));
         double bmin = Math.min (b0, Math.min (b1, b2));
         double bmax = Math.max (b0, Math.max (b1, b2));
         if (amin > bmax || bmin > amax) {
            return true;
         }
      }
      return false;
   }

   /**
    * Returns {@code true} if the vertices {@code qb0}, {@code qb1},
    * {@code qb2} of a triangle B lie definitely and strictly on one side of
    * the plane of triangle A, given by {@code pa0}, {@code pa1}, {@code
    * pa2}, so that the triangles cannot intersect. Each point is given by
    * the three values starting at its offset within the coordinate arrays
    * {@code ca} and {@code cb}. The test uses the same quick orientation
    * calculation and error bound as the first stage of {@link
    * #intersectEdgeTriangle}, so that if A's points are those of a face, in
    * the order of its half-edges starting at {@code he0.tail}, and this
    * method returns {@code true}, then that method will report no
    * intersection between the face and any edge of B. A return value of
    * {@code false} is inconclusive.
    *
    * @param ca coordinates for triangle A
    * @param pa0 offset of the first point of A
    * @param pa1 offset of the second point of A
    * @param pa2 offset of the third point of A
    * @param cb coordinates for triangle B
    * @param qb0 offset of the first point of B
    * @param qb1 offset of the second point of B
    * @param qb2 offset of the third point of B
    * @param maxlen upper bound on all edge lengths and vertex
    * separations, as for {@link #intersectEdgeTriangle}
    * @return {@code true} if B is definitely on one side of the plane of A
    */
   public static boolean triangleOnOneSideFast (
      double[] ca, int pa0, int pa1, int pa2,
      double[] cb, int qb0, int qb1, int qb2, double maxlen) {

      double maxerr = ORIENT_EPS*6*maxlen*maxlen*maxlen;
      double x0 = ca[pa0], y0 = ca[pa0+1], z0 = ca[pa0+2];
      double r1x = ca[pa1]-x0, r1y = ca[pa1+1]-y0, r1z = ca[pa1+2]-z0;
      double r2x = ca[pa2]-x0, r2y = ca[pa2+1]-y0, r2z = ca[pa2+2]-z0;
      double o0 = orient3dFast (
         r1x, r1y, r1z, r2x, r2y, r2z,
         cb[qb0]-x0, cb[qb0+1]-y0, cb[qb0+2]-z0, maxerr);
      if (o0 == 0) {
         return false;
      }
      double o1 = orient3dFast (
         r1x, r1y, r1z, r2x, r2y, r2z,
         cb[qb1]-x0, cb[qb1+1]-y0, cb[qb1+2]-z0, maxerr);
      if (o1 == 0 || (o0 < 0) != (o1 < 0)) {
         return false;
      }
      double o2 = orient3dFast (
         r1x, r1y, r1z, r2x, r2y, r2z,
         cb[qb2]-x0, cb[qb2+1]-y0, cb[qb2+2]-z0, maxerr);
      return (o2 != 0 && (o0 < 0) == (o2 < 0));
   }

   /**
    * Tests for the intersection of an edge and a triangle described by a
    * face. Returns an intersection and a non-zero set of flags if there
    * is. Flags may include {@link #INTERSECTS} (always set if there is an
    * intersection), {@link #TAIL_OUTSIDE}, {@link #TAIL_ON_TRIANGLE}, {@link
    * #HEAD_ON_TRIANGLE}, {@link #E01_ON_SEGMENT}, {@link #E12_ON_SEGMENT}, and
    * {@link #E20_ON_SEGMENT}.  If there is an intersection, and
    * <code>ipnt</code> is non-<code>null</code>, then the intersection point
    * is computed and returned in <code>ipnt</code>.
    * 
    * <p>If {@code maxlen > 0}, the method first performs a quick numeric
    * calculation to see if the intersection can be determined within to
    * tolerance based on <code>maxlen</code>. If it cannot, then a more
    * detailed calculation is performed using robust predicates. In order to
    * work properly, <code>maxlen</code> must be {@code >=} the length of the
    * edge and any of the face edges. If <code>maxlen</code> = 0, then the
    * robust predicates are called directly.
    *
    * <p>If tie-breaking is needed, then this is done using "Simulation of
    * Simplicity", as described in the class header, by assigning unique
    * indices to each vertex based on their underlying mesh indices. If the
    * meshes are different, then if <code>edgeOnMesh0</code> is
    * <code>true</code>, we increment the face vertex indices by the number of
    * vertices on the edge mesh, while if it is <code>false</code> we increment
    * the edge vertex indices by the number of vertices on the face mesh.
    *
    * @param ipnt if non-<code>null</code> and if the edge and face intersect,
    * returns the intersection point
    * @param edge edge to test for intersection
    * @param face face to test for intersection
    * @param maxlen if {@code > 0}, specifies an upper bound for the length of
    * the edge and face edges which is used to see if the intersection can be
    * determined using regular double precision
    * @param edgeOnMesh0 used to determine vertex indices for tie-breaking,
    * as described above
    * @param worldCoords if <code>true</code>, computes the intersection
    * in world coordinates. Otherwise, mesh local coordinates are used.
    * 
    * @return code 0 if there is no intersection; flags describing the
    * intersection if there is
    */
   public static int intersectEdgeTriangle (
      IntersectionPoint ipnt, HalfEdge edge, Face face, double maxlen,
      boolean edgeOnMesh0, boolean worldCoords) {

      if (!nativeSupportLoaded) {
         initialize();
      }

      Vertex3d vt = edge.getTail();
      Vertex3d vh = edge.getHead();

      Vertex3d v0 = face.he0.getTail();
      Vertex3d v1 = face.he0.getHead();
      Vertex3d v2 = face.he0.getNext().getHead();

      Point3d pt, ph, p0, p1, p2;

      if (worldCoords) {
         pt = getWorldPoint (vt);
         ph = getWorldPoint (vh);
         p0 = getWorldPoint (v0);
         p1 = getWorldPoint (v1);
         p2 = getWorldPoint (v2);
      }
      else {
         pt = vt.pnt;
         ph = vh.pnt;
         p0 = v0.pnt;
         p1 = v1.pnt;
         p2 = v2.pnt;
      }

      int res = -1;
      if (maxlen > 0) {
         // ipnt receives the edge and face coordinates, avoiding allocation
         res = segmentTriangleFast (ipnt, pt, ph, p0, p1, p2, maxlen);
         if (res > 0) {
            // There was an intersection. Compute ipnt from its edge 
            // coordinates and set its internal coordinates for whichever
            // feature (edge or face) is associated with mesh0.
            double s = ipnt.x;
            double c1 = ipnt.y;
            double c2 = ipnt.z;
            ipnt.combine (1-s, pt, s, ph);
            if (edgeOnMesh0) {
               // edge interpolation
               ipnt.setFeatureCoordinates (s, 0);
            }
            else {
               // face interpolation
               ipnt.setFeatureCoordinates (c1, c2);
            }
         }        
      }
      if (res == -1 && segmentTriangleBoxesDisjoint (pt, ph, p0, p1, p2)) {
         // bounding boxes are strictly separated, so there can be no
         // intersection even with symbolic perturbation
         res = 0;
      }
      if (res == -1) {
         // collect edge-face indices and call robust pred
         int it = vt.getIndex();
         int ih = vh.getIndex();
         int i0 = v0.getIndex();
         int i1 = v1.getIndex();
         int i2 = v2.getIndex(); 

         if (vt.getMesh() != v0.getMesh()) {
            if (edgeOnMesh0) {
               int numv0 = vt.getMesh().numVertices();
               i0 += numv0;
               i1 += numv0;
               i2 += numv0;
            }
            else {
               int numv0 = v0.getMesh().numVertices();
               it += numv0;
               ih += numv0;
            }        
         }
         res = intersectSegmentTriangle (
            ipnt, it, pt, ih, ph, i0, p0, i1, p1, i2, p2);
         if (res > 0) {
            // There was an intersection. Compute the appropriate interpolation
            // parameters:
            if (edgeOnMesh0) {
               // edge interpolation parameter
               Vector3d uvec = new Vector3d();
               uvec.sub (ph, pt);
               double mag = uvec.norm();
               if (mag == 0) {
                  ipnt.setFeatureCoordinates (0, 0);
               }
               else {
                  Vector3d dvec = new Vector3d();
                  dvec.sub (ipnt, pt);
                  ipnt.setFeatureCoordinates (dvec.norm()/mag, 0);
               }
            }
            else {
               // barycentric coordinates for face
               double[] coords = computeBarycentricCoords (p0, p1, p2, ipnt);
               ipnt.setFeatureCoordinates (coords[0], coords[1]);
            }
         }
      }
      return res;
   }
      
   /**
    * Tests for the intersection of a line segment and a triangle described by
    * a face. Returns 0 is there is no intersection and a non-zero set of flags
    * if there is. Flags may include {@link #INTERSECTS} (always set if there
    * is an intersection), {@link #TAIL_OUTSIDE}, {@link #TAIL_ON_TRIANGLE},
    * {@link #HEAD_ON_TRIANGLE}, {@link #E01_ON_SEGMENT}, {@link
    * #E12_ON_SEGMENT}, and {@link #E20_ON_SEGMENT}.  If there is an
    * intersection, and <code>ipnt</code> is non-<code>null</code>, then the
    * intersection point is computed and returned in <code>ipnt</code>.
    * 
    * <p>If {@code maxlen > 0}, the method first performs a quick numeric
    * calculation to see if the intersection can be determined within to
    * tolerance based on <code>maxlen</code>. If it cannot, then a more
    * detailed calculation is performed using robust predicates. In order to
    * work properly, <code>maxlen</code> must be {@code >=} the length of the
    * segment and any of the face edges. If <code>maxlen</code> = 0, then the
    * robust predicates are called directly.
    *
    * <p>If tie-breaking is needed, then this is done using "Simulation of
    * Simplicity", as described in the class header, by assigning unique
    * indices to each vertex based on their underlying mesh indices. Vertices
    * for the line segment end points (<code>pt</code> and <code>ph</code>) are
    * assigned 0 and 1, while for the face vertices indices are assigned using
    * their underlying mesh vertices plus 2.
    *
    * <p>For tie-breaking purposes, it is assumed that the line segment is a
    * stand-alone primitive and independent of the face mesh. If multiple
    * queries are performed with the same line segment and different faces from
    * the same mesh, then <code>pt</code> and <code>ph</code> should always
    * refer to the same segment end points.
    *
    * @param ipnt if non-<code>null</code> and if the segment and face
    * intersect, returns the intersection point
    * @param pt tail point of the line segment
    * @param ph head point of the line segment
    * @param face face to test for intersection
    * @param maxlen if {@code > 0}, specifies an upper bound for the length of
    * the edge and face edges which is used to see if the intersection can be
    * determined using regular double precision
    * @param worldCoords if <code>true</code>, computes the intersection
    * in world coordinates. Otherwise, mesh local coordinates are used.
    * 
    * @return code 0 if there is no intersection; flags describing the
    * intersection if there is
    */
   public static int intersectSegmentTriangle (
      Point3d ipnt, Point3d pt, Point3d ph, Face face,
      double maxlen, boolean worldCoords) {

      if (!nativeSupportLoaded) {
         initialize();
      }

      Vertex3d v0 = face.he0.getTail();
      Vertex3d v1 = face.he0.getHead();
      Vertex3d v2 = face.he0.getNext().getHead();

      Point3d p0, p1, p2;

      if (worldCoords) {
         p0 = getWorldPoint (v0);
         p1 = getWorldPoint (v1);
         p2 = getWorldPoint (v2);
      }
      else {
         p0 = v0.pnt;
         p1 = v1.pnt;
         p2 = v2.pnt;
      }

      int res = -1;
      if (maxlen > 0) {
         double[] coords = new double[3];
         res = intersectSegmentTriangleFast (
            coords, pt, ph, p0, p1, p2, maxlen);
         if (res > 0) {
            // There was an intersection. Compute ipnt from its edge 
            // coordinate.
            ipnt.combine (1-coords[0], pt, coords[0], ph);
         }
      }
      if (res == -1) {
         // collect segment-face and call robust pred
         int it = 0;
         int ih = 1;
         int i0 = v0.getIndex()+2;
         int i1 = v1.getIndex()+2;
         int i2 = v2.getIndex()+2;
         res = intersectSegmentTriangle (
            ipnt, it, pt, ih, ph, i0, p0, i1, p1, i2, p2);
      }
      return res;
   }

   /**
    * Fast test to see if p3 is "below", or "inside" the plane formed by the
    * counterclockwise triangle p0, p1, p2. This is done by computing the and
    * returning the volume of the corresponding tetrahedron. p3 is "below" if
    * this volume is negative, and "above" if it is positive. If the volume can
    * not be determined accurately within machine precision, the 0 is returned.
    * To help determine this precision, the argument {@code maxlen} may be
    * used; this should be {@code >=} the maximum length of all edges
    * associated with the calculation. If {@code maxlen} is given as zero, then
    * it is computed automatically from the edges of the tetrahedron.

    * @param p0 first triangle point
    * @param p1 second triangle point
    * @param p2 third triangle point
    * @param p3 point to test
    * @param maxlen optional; if {@code > 0}, should be the maximum length
    * of all edges associated with the calculation
    * @return positive or negative if p3 is above or inside the plane, or 0 if
    * this cannot be determined.
    */
   public static double orient3dFast (
      Vector3d p0, Vector3d p1, Vector3d p2, Vector3d p3, double maxlen) {

      Vector3d r1 = new Vector3d();
      Vector3d r2 = new Vector3d();
      Vector3d r3 = new Vector3d();

      r1.sub (p1, p0);
      r2.sub (p2, p0);
      r3.sub (p3, p0);

      if (maxlen == 0) {
         double maxSqr = r1.normSquared();
         double nrmSqr = r2.normSquared();
         if (nrmSqr > maxSqr) {
            maxSqr = nrmSqr;
         }
         nrmSqr = r3.normSquared();
         if (nrmSqr > maxSqr) {
            maxSqr = nrmSqr;
         }
         maxlen = Math.sqrt (maxSqr);
      }
      double maxerr = ORIENT_EPS*6*maxlen*maxlen*maxlen;

      return orient3dFast (r1, r2, r3, maxerr);
   }

   /**
    * Computes the volume of the tet formed by the direction vectors a, b, c.
    * Also computes the rounding error associated with this calculation, using
    * the formulation given by equation (5) of Aftosmis, et al. 1998 ``Robust
    * and Efficient Cartesian Mesh Generation for Component-Based Geometry''.
    * If the volume is within this error bound, the method simply returns 0.
    */
   private static double orient3dFast (
      Vector3d a, Vector3d b, Vector3d c, double maxerr) {
      return orient3dFast (a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, maxerr);
   }

   /**
    * Scalar version of {@link #orient3dFast(Vector3d,Vector3d,Vector3d,double)},
    * with a, b and c given by (ax,ay,az), (bx,by,bz) and (cx,cy,cz).
    */
   private static double orient3dFast (
      double ax, double ay, double az, double bx, double by, double bz,
      double cx, double cy, double cz, double maxerr) {

      double cybx = cy*bx;
      double cxby = cx*by;
      double cxay = cx*ay;
      double cyax = cy*ax;
      double axby = ax*by;
      double aybx = ay*bx;

      double res = az*(cybx-cxby) + bz*(cxay-cyax) + cz*(axby-aybx);
      double abs = (res < 0 ? -res : res);

      // check the coarser error bound first
      if (abs > maxerr) {
         return res;
      }

      if (cybx < 0) {
         cybx = -cybx;
      }
      if (cxby < 0) {
         cxby = -cxby;
      }
      if (cxay < 0) {
         cxay = -cxay;
      }
      if (cyax < 0) {
         cyax = -cyax;
      }
      if (axby < 0) {
         axby = -axby;
      }
      if (aybx < 0) {
         aybx = -aybx;
      }
      if (az < 0) {
         az = -az;
      }
      if (bz < 0) {
         bz = -bz;
      }
      if (cz < 0) {
         cz = -cz;
      }

      maxerr = ORIENT_EPS*(az*(cybx+cxby) + bz*(cxay+cyax) + cz*(axby+aybx));
      if (abs > maxerr) {
         return res;
      }
      else {
         return 0;
      }
   }

   /**
    * Tests for the intersection of a line segment and a triangle described by
    * a face using double precision arithmetic. Returns -1 if this cannot be
    * determined using double precision arithmetic. Otherise, returns 0 is
    * there is no intersection and a non-zero set of flags if there is. Flags
    * may include {@link #INTERSECTS} (always set if there is an intersection),
    * and {@link #TAIL_OUTSIDE} if the tail of the segment is outside the
    * triangle (in a counterclockwise sense). If there is an intersection, and
    * <code>ipnt</code> is non-<code>null</code>, then the intersection point
    * is computed and returned in <code>ipnt</code>.
    * 
    * @param coords if non-<code>null</code> and the segment and face
    * intersect, returns the point coordinates with respect to both the edge
    * and the face. This includes the s coordinate in range [0,1] that
    * describes the point position along the edge (with 0 corresponding to the
    * tail), and two barycentric coordinates b1 and b2 such that the point is
    * given by (1-b1-b2)*p0 + b1*p1 + b2*p2.
    * @param pt tail point of the line segment
    * @param ph head point of the line segment
    * @param p0 first face vertex point
    * @param p1 second face vertex point
    * @param p2 third face vertex point
    * @param maxlen maximum length used to determine if the computation can be
    * done using double precision arithmetic. Should be {@code >=} the length
    * of the segment and any of the face edges.
    * @return -1 if intersection cannot be determined using double precision
    * arithmetic; 0 if there is no intersection; flags describing the
    * intersection if there is
    */
   public static int intersectSegmentTriangleFast (
      double[] coords, Point3d pt, Point3d ph,
      Point3d p0, Point3d p1, Point3d p2, double maxlen) {

      if (coords == null) {
         return segmentTriangleFast (null, pt, ph, p0, p1, p2, maxlen);
      }
      Point3d c = new Point3d();
      int res = segmentTriangleFast (c, pt, ph, p0, p1, p2, maxlen);
      if (res > 0) {
         c.get (coords);
      }
      return res;
   }

   /**
    * Implements {@link #intersectSegmentTriangleFast}, returning the
    * coordinates (if {@code coords} is non-null and there is an
    * intersection) in the x, y, z fields of {@code coords}, so that callers
    * can supply existing storage.
    */
   private static int segmentTriangleFast (
      Point3d coords, Point3d pt, Point3d ph,
      Point3d p0, Point3d p1, Point3d p2, double maxlen) {

      // course upper error bound for orient3d. This only works if maxlen is >=
      // all segment and edge lengths.
      double maxerr = ORIENT_EPS*6*maxlen*maxlen*maxlen;

      // scalar arithmetic avoids allocating temporary vectors
      double r1x = p1.x-p0.x, r1y = p1.y-p0.y, r1z = p1.z-p0.z;
      double r2x = p2.x-p0.x, r2y = p2.y-p0.y, r2z = p2.z-p0.z;
      double t = orient3dFast (
         r1x, r1y, r1z, r2x, r2y, r2z,
         pt.x-p0.x, pt.y-p0.y, pt.z-p0.z, maxerr);
      if (t == 0) {
         return -1;
      }
      double h = orient3dFast (
         r1x, r1y, r1z, r2x, r2y, r2z,
         ph.x-p0.x, ph.y-p0.y, ph.z-p0.z, maxerr);
      if (h == 0) {
         return -1;
      }
      int coordSign;

      // if (h < -tol && t < -tol) || (h > tol && t > tol) then both
      // the head and tail of the edge are definitely on the same
      // side of the face plane and there is no intersection.
      // Otherwise, if (-tol <= h <= tol || -tol <= t <= tol),
      // then head or tail are too close to the face plane to
      // tell and we return "don't know" (-1).
      if (h < 0) {
         if (t < 0) {
            return 0;
         }
         coordSign = -1;
      }
      else {
         if (t > 0) {
            return 0;
         }
         coordSign = 1;
      }
      
      double r0x = p0.x-ph.x, r0y = p0.y-ph.y, r0z = p0.z-ph.z;
      r1x = p1.x-ph.x; r1y = p1.y-ph.y; r1z = p1.z-ph.z;
      r2x = p2.x-ph.x; r2y = p2.y-ph.y; r2z = p2.z-ph.z;
      double rtx = pt.x-ph.x, rty = pt.y-ph.y, rtz = pt.z-ph.z;
      
      // b0, b1 and b2 are the non-normalized barycentric coordinates
      // of the intersection point with respect to the three triangle
      // vertices. If any bi < -tol, then the intersection point is
      // definitely *outside* the triangle. If any -tol <= bi <= tol,
      // then the intersection point is too close to an edge to tell.
      double b0 = coordSign*orient3dFast (
         r2x, r2y, r2z, r1x, r1y, r1z, rtx, rty, rtz, maxerr);
      if (b0 == 0) {
         return -1;
      }
      else if (b0 < 0) {
         return 0;
      }
      double b1 = coordSign*orient3dFast (
         r0x, r0y, r0z, r2x, r2y, r2z, rtx, rty, rtz, maxerr);
      if (b1 == 0) {
         return -1;
      }
      else if (b1 < 0) {
         return 0;
      }
      double b2 = coordSign*orient3dFast (
         r1x, r1y, r1z, r0x, r0y, r0z, rtx, rty, rtz, maxerr);
      if (b2 == 0) {
         return -1;
      }
      else if (b2 < 0) {
         return 0;
      }
      double s = Math.abs(t)/(Math.abs(t)+Math.abs(h));
      if (coords != null) {
         double sum = b0 + b1 + b2;
         coords.set (s, b1/sum, b2/sum);
      }
      int rcode = RobustPreds.INTERSECTS;
      if (coordSign == -1) {
         rcode |= RobustPreds.TAIL_OUTSIDE;
      }
      return rcode;
   }

    /**
    * Tests for the intersection of a line segment and a triangle.  Returns 0
    * is there is no intersection and a non-zero set of flags if there
    * is. Flags may include {@link #INTERSECTS} (always set if there is an
    * intersection), {@link #TAIL_OUTSIDE}, {@link #TAIL_ON_TRIANGLE}, {@link
    * #HEAD_ON_TRIANGLE}, {@link #E01_ON_SEGMENT}, {@link #E12_ON_SEGMENT}, and
    * {@link #E20_ON_SEGMENT}.  If there is an intersection, and
    * <code>ipnt</code> is non-<code>null</code>, then the intersection point
    * is computed and returned in <code>ipnt</code>.
    * 
    * <p>The computation first performs a quick numeric calculation to see if
    * the intersection can be determined within regular double precision
    * tolerances. If it cannot, then a more detailed calculation is performed
    * using robust predicates.
    *
    * <p>If tie-breaking is needed, then this is done using "Simulation of
    * Simplicity", as described in the class header, using the indices
    * supplied for each vertex. These should be unique to each vertex
    * across all queries.
    *
    * @param ipnt if non-<code>null</code> and if the edge and triangle
    * intersect, returns the intersection point
    * @param it tie-breaking index for tail segment vertex
    * @param pt position of tail segment vertex
    * @param ih tie-breaking index for head segment vertex
    * @param ph position of head segment vertex
    * @param i0 tie-breaking index for first face vertex
    * @param p0 position of first face vertex
    * @param i1 tie-breaking index for second face vertex
    * @param p1 position of second face vertex
    * @param i2 tie-breaking index for third face vertex
    * @param p2 position of third face vertex
    * @return code 0 if there is no intersection; flags describing the
    * intersection if there is
    */
   public static int intersectSegmentTriangle (
      Point3d ipnt, 
      int it, Vector3d pt, int ih, Vector3d ph, 
      int i0, Vector3d p0, int i1, Vector3d p1, int i2, Vector3d p2) {

      if (!nativeSupportLoaded) {
         initialize();
      }
      if (ipnt == null) {
         // right now, jniMethod needs ipnt regardless
         ipnt = new Point3d();
      }
      int rc =
         jniIntersectSegmentTriangle (
            it, pt.x, pt.y, pt.z,
            ih, ph.x, ph.y, ph.z,
            i0, p0.x, p0.y, p0.z,
            i1, p1.x, p1.y, p1.z,
            i2, p2.x, p2.y, p2.z, ipnt);
      return rc;
   }

   /**
    * Compute the barycentric coordinates (s, t) of px wrt the vertices p0, p1,
    * p2, such that px = (1-s-t)*p0 + s*p1 + t*p2.
    */
   static double[] computeBarycentricCoords (
      Point3d p0, Point3d p1, Point3d p2, Point3d px) {

      Vector3d v1 = new Vector3d();
      Vector3d v2 = new Vector3d();
      Vector3d vx = new Vector3d();
      v1.sub (p1, p0);
      v2.sub (p2, p0);
      vx.sub (px, p0);
      Vector3d nrm = new Vector3d();
      nrm.cross (v1, v2);
      double[] coords = new double[2];
      switch (nrm.maxAbsIndex()) {
         case 0: {
            // calculate in y-z plane
            coords[0] = ( v2.z*vx.y - v2.y*vx.z)/nrm.x;
            coords[1] = (-v1.z*vx.y + v1.y*vx.z)/nrm.x;
            break;
         }
         case 1: {
            // calculate in z-x plabe
            coords[0] = ( v2.x*vx.z - v2.z*vx.x)/nrm.y;
            coords[1] = (-v1.x*vx.z + v1.z*vx.x)/nrm.y;
            break;
         }
         default: { // will be 2
            // calculate in x-y plabe
            coords[0] = ( v2.y*vx.x - v2.x*vx.y)/nrm.z;
            coords[1] = (-v1.y*vx.x + v1.x*vx.y)/nrm.z;
            break;
         }
      }
      return coords;
   }

   // ------------------------------------------------------------------
   // Exact 2D predicates. These are implemented in Java and do not require
   // the native library. Exactness assumes that no intermediate products
   // overflow or underflow, which holds for coordinates whose magnitudes lie
   // well within about 1e-100 to 1e100.
   // ------------------------------------------------------------------

   /**
    * Relation returned by {@link #intersectSegments2d}: the segments do not
    * intersect.
    */
   public static final int SEG_DISJOINT = 0;

   /**
    * Relation returned by {@link #intersectSegments2d}: the segments cross at
    * a single point interior to both.
    */
   public static final int SEG_CROSSING = 1;

   /**
    * Relation returned by {@link #intersectSegments2d}: the segments meet at
    * a single point, which is an endpoint of at least one of them.
    */
   public static final int SEG_TOUCHING = 2;

   /**
    * Relation returned by {@link #intersectSegments2d}: the segments are
    * collinear and overlap, possibly only at a shared endpoint.
    */
   public static final int SEG_COLLINEAR = 3;

   private static final double EPS = 0x1p-53; // unit round-off

   // Bound on the relative error of orient2dFast, from Shewchuk's
   // ccwerrboundA = (3 + 16 eps) eps
   private static final double ORIENT2D_ERR = (3.0 + 16.0*EPS)*EPS;

   // splits a double into two 26-bit halves, for exact products
   private static final double SPLITTER = 134217729.0; // 2^27 + 1

   /**
    * Computes the 2D orientation determinant
    * <pre>
    * (bx-ax)*(cy-ay) - (by-ay)*(cx-ax)
    * </pre>
    * using ordinary double-precision arithmetic. The result is positive if
    * a, b, c are arranged counterclockwise, but the sign may be wrong when
    * the points are nearly collinear. Use {@link #orient2d} for the exact
    * sign.
    */
   public static double orient2dFast (
      double ax, double ay, double bx, double by, double cx, double cy) {
      return (ax-cx)*(by-cy) - (ay-cy)*(bx-cx);
   }

   /**
    * Returns the exact sign of the 2D orientation determinant of points a,
    * b, c: 1 if they are arranged counterclockwise, -1 if clockwise, and 0
    * if they are exactly collinear. A floating-point filter is applied
    * first, so that the exact computation is performed only when the
    * filter cannot determine the sign.
    */
   public static int orient2d (
      double ax, double ay, double bx, double by, double cx, double cy) {

      double detleft = (ax-cx)*(by-cy);
      double detright = (ay-cy)*(bx-cx);
      double det = detleft - detright;
      double detsum;
      if (detleft > 0) {
         if (detright <= 0) {
            return sign (det);
         }
         detsum = detleft + detright;
      }
      else if (detleft < 0) {
         if (detright >= 0) {
            return sign (det);
         }
         detsum = -detleft - detright;
      }
      else {
         // detleft is exactly 0, since (ax-cx) and (by-cy) are 0 only if
         // the coordinates are equal, and det = -detright has the correct
         // sign
         return sign (det);
      }
      double errbound = ORIENT2D_ERR*detsum;
      if (det >= errbound) {
         return 1;
      }
      else if (-det >= errbound) {
         return -1;
      }
      else {
         return orient2dExact (ax, ay, bx, by, cx, cy);
      }
   }

   /**
    * Returns the exact sign of the 2D orientation determinant of points a,
    * b, c, as described for {@link #orient2d(double,double,double,double,
    * double,double)}.
    */
   public static int orient2d (Vector2d a, Vector2d b, Vector2d c) {
      return orient2d (a.x, a.y, b.x, b.y, c.x, c.y);
   }

   private static int sign (double x) {
      return x > 0 ? 1 : (x < 0 ? -1 : 0);
   }

   /**
    * Computes the sign of the orientation determinant exactly, without a
    * filter. The determinant is expanded as a sum of six products, each of
    * which is represented exactly as the sum of two doubles using the
    * Two-Product method. The twelve terms are then summed exactly into a
    * nonoverlapping expansion, whose largest nonzero component gives the
    * sign.
    */
   static int orient2dExact (
      double ax, double ay, double bx, double by, double cx, double cy) {

      double[] h = new double[12];
      int len = 0;
      len = growProduct (h, len, ax, by);
      len = growProduct (h, len, -ay, bx);
      len = growProduct (h, len, bx, cy);
      len = growProduct (h, len, -by, cx);
      len = growProduct (h, len, cx, ay);
      len = growProduct (h, len, -cy, ax);
      for (int i=len-1; i>=0; i--) {
         if (h[i] != 0) {
            return h[i] > 0 ? 1 : -1;
         }
      }
      return 0;
   }

   /**
    * Adds the exact product a*b to the nonoverlapping expansion h[0..len-1],
    * which is ordered by increasing magnitude (ignoring zeros), and returns
    * the new length.
    */
   private static int growProduct (double[] h, int len, double a, double b) {
      // Dekker/Shewchuk Two-Product: p + e = a*b exactly
      double p = a*b;
      double c = SPLITTER*a;
      double ahi = c - (c - a);
      double alo = a - ahi;
      c = SPLITTER*b;
      double bhi = c - (c - b);
      double blo = b - bhi;
      double e = alo*blo - (((p - ahi*bhi) - alo*bhi) - ahi*blo);
      len = growExpansion (h, len, e);
      return growExpansion (h, len, p);
   }

   /**
    * Shewchuk's Grow-Expansion: adds x to the nonoverlapping expansion
    * h[0..len-1] and returns the new length, which is len+1.
    */
   private static int growExpansion (double[] h, int len, double x) {
      double q = x;
      for (int i=0; i<len; i++) {
         double hi = h[i];
         double s = q + hi;
         double bv = s - q;
         double err = (q - (s - bv)) + (hi - bv);
         h[i] = err;
         q = s;
      }
      h[len] = q;
      return len+1;
   }

   /**
    * Returns the exact sign of the cross product of the 2D directions (b1 -
    * a1) and (b2 - a2): 1 if the second direction is counterclockwise from
    * the first (by less than 180 degrees), -1 if it is clockwise, and 0 if
    * the directions are parallel or antiparallel. A floating-point filter is
    * applied first, followed if necessary by an exact BigDecimal
    * computation.
    */
   public static int crossDirections2d (
      Vector2d a1, Vector2d b1, Vector2d a2, Vector2d b2) {
      double dx1 = b1.x-a1.x;
      double dy1 = b1.y-a1.y;
      double dx2 = b2.x-a2.x;
      double dy2 = b2.y-a2.y;
      double l = dx1*dy2;
      double r = dy1*dx2;
      double det = l - r;
      // each difference has relative error eps, each product 3 eps, and
      // the subtraction adds eps
      double errbound = 5*EPS*(Math.abs(l) + Math.abs(r));
      if (det > errbound) {
         return 1;
      }
      else if (-det > errbound) {
         return -1;
      }
      BigDecimal bx1 = new BigDecimal(b1.x).subtract (new BigDecimal(a1.x));
      BigDecimal by1 = new BigDecimal(b1.y).subtract (new BigDecimal(a1.y));
      BigDecimal bx2 = new BigDecimal(b2.x).subtract (new BigDecimal(a2.x));
      BigDecimal by2 = new BigDecimal(b2.y).subtract (new BigDecimal(a2.y));
      return bx1.multiply(by2).subtract(by1.multiply(bx2)).signum();
   }

   /**
    * Computes the orientation determinant of a, b, c exactly, using
    * BigDecimal arithmetic. The result is positive if a, b, c are
    * counterclockwise.
    */
   public static BigDecimal orient2dBig (Vector2d a, Vector2d b, Vector2d c) {
      BigDecimal ax = new BigDecimal (a.x);
      BigDecimal ay = new BigDecimal (a.y);
      BigDecimal bx = new BigDecimal (b.x).subtract (ax);
      BigDecimal by = new BigDecimal (b.y).subtract (ay);
      BigDecimal cx = new BigDecimal (c.x).subtract (ax);
      BigDecimal cy = new BigDecimal (c.y).subtract (ay);
      return bx.multiply(cy).subtract (by.multiply(cx));
   }

   /**
    * Determines how two 2D segments (a,b) and (c,d) intersect, using exact
    * arithmetic. Neither segment may be degenerate (i.e., have coincident
    * endpoints).
    *
    * @return one of {@link #SEG_DISJOINT}, {@link #SEG_CROSSING}, {@link
    * #SEG_TOUCHING} or {@link #SEG_COLLINEAR}
    */
   public static int intersectSegments2d (
      Vector2d a, Vector2d b, Vector2d c, Vector2d d) {

      int o1 = orient2d (a, b, c);
      int o2 = orient2d (a, b, d);
      if (o1 == 0 && o2 == 0) {
         // collinear: compare intervals along the dominant axis of (a,b),
         // which is exact since all points lie on the same line
         boolean useX = Math.abs(b.x-a.x) >= Math.abs(b.y-a.y);
         double sa = useX ? a.x : a.y;
         double sb = useX ? b.x : b.y;
         double sc = useX ? c.x : c.y;
         double sd = useX ? d.x : d.y;
         double lo = Math.max (Math.min(sa,sb), Math.min(sc,sd));
         double hi = Math.min (Math.max(sa,sb), Math.max(sc,sd));
         return lo <= hi ? SEG_COLLINEAR : SEG_DISJOINT;
      }
      if (o1*o2 > 0) {
         return SEG_DISJOINT;
      }
      int o3 = orient2d (c, d, a);
      int o4 = orient2d (c, d, b);
      if (o3*o4 > 0) {
         return SEG_DISJOINT;
      }
      if (o1 != 0 && o2 != 0 && o3 != 0 && o4 != 0) {
         return SEG_CROSSING;
      }
      else {
         return SEG_TOUCHING;
      }
   }

   /**
    * Returns {@code true} if point p lies on the closed segment (a,b), using
    * exact arithmetic. The segment must not be degenerate.
    */
   public static boolean onSegment2d (Vector2d p, Vector2d a, Vector2d b) {
      if (orient2d (a, b, p) != 0) {
         return false;
      }
      if (Math.abs(b.x-a.x) >= Math.abs(b.y-a.y)) {
         return Math.min(a.x,b.x) <= p.x && p.x <= Math.max(a.x,b.x);
      }
      else {
         return Math.min(a.y,b.y) <= p.y && p.y <= Math.max(a.y,b.y);
      }
   }

   /**
    * Compares the positions of two points p and q along the directed line
    * from a to b, assuming that all four points are collinear. The
    * comparison is exact. The segment (a,b) must not be degenerate.
    *
    * @return -1 if p comes before q, 1 if it comes after, and 0 if p and q
    * coincide
    */
   public static int comparePointsAlong2d (
      Vector2d a, Vector2d b, Vector2d p, Vector2d q) {
      double dx = b.x-a.x;
      double dy = b.y-a.y;
      // explicit comparisons, rather than Double.compare, so that -0.0 and
      // 0.0 compare as equal
      int cmp;
      if (Math.abs(dx) >= Math.abs(dy)) {
         cmp = (p.x < q.x ? -1 : (p.x > q.x ? 1 : 0));
         return dx > 0 ? cmp : -cmp;
      }
      else {
         cmp = (p.y < q.y ? -1 : (p.y > q.y ? 1 : 0));
         return dy > 0 ? cmp : -cmp;
      }
   }

   /**
    * Compares the position, along the directed segment from a to b, of the
    * point where the segment crosses the line through (c0,c1), with that of
    * a point p on the segment. The comparison is exact. a and b must lie
    * strictly on opposite sides of the line (c0,c1). If p does not lie
    * exactly on the segment, the result is that for the point where the
    * line through p parallel to (c0,c1) meets the segment.
    *
    * @return -1 if the crossing comes before p, 1 if it comes after, and 0
    * if p lies on the line (c0,c1)
    */
   public static int compareCrossingToPoint2d (
      Vector2d a, Vector2d b, Vector2d c0, Vector2d c1, Vector2d p) {
      int oa = orient2d (c0, c1, a);
      int ob = orient2d (c0, c1, b);
      if (oa*ob >= 0) {
         throw new IllegalArgumentException (
            "a and b are not strictly on opposite sides of (c0,c1)");
      }
      int op = orient2d (c0, c1, p);
      if (op == 0) {
         return 0;
      }
      // p comes before the crossing if it is on a's side
      return op == oa ? 1 : -1;
   }

   /**
    * Compares the positions, along the directed segment from a to b, of the
    * points where the segment crosses the lines through (c0,c1) and
    * (d0,d1). The comparison is exact: a floating-point filter is applied
    * first, followed if necessary by an exact BigDecimal computation. a and
    * b must lie strictly on opposite sides of both lines.
    *
    * <p>If the crossing parameters are t_c = A_c/(A_c-B_c) and t_d =
    * A_d/(A_d-B_d), where A_c and B_c are the orientation determinants of
    * (c0,c1,a) and (c0,c1,b), and similarly for d, the comparison is that
    * of A_c (A_d-B_d) with A_d (A_c-B_c), after normalizing the signs so
    * that the denominators are positive.
    *
    * @return -1 if the crossing of (c0,c1) comes before that of (d0,d1), 1
    * if it comes after, and 0 if the crossings coincide
    */
   public static int compareCrossingsAlong2d (
      Vector2d a, Vector2d b,
      Vector2d c0, Vector2d c1, Vector2d d0, Vector2d d1) {

      int sca = orient2d (c0, c1, a);
      int sda = orient2d (d0, d1, a);
      if (sca*orient2d (c0, c1, b) >= 0 || sda*orient2d (d0, d1, b) >= 0) {
         throw new IllegalArgumentException (
            "a and b are not strictly on opposite sides of both lines");
      }
      // floating point filter. Each determinant has an absolute error of at
      // most ORIENT2D_ERR times the sum of the magnitudes of its two terms.
      double[] tmp = new double[2];
      // The determinants are evaluated relative to c0 or d0, i.e., as
      // orient(c1,a,c0) rather than orient(c0,c1,a), which has the same
      // value but much less cancellation when (c0,c1) is short compared
      // with its distance from a.
      double ac = sca*orient2dWithBound (c1, a, c0, tmp);
      double eac = tmp[0];
      double bc = sca*orient2dWithBound (c1, b, c0, tmp);
      double ebc = tmp[0];
      double ad = sda*orient2dWithBound (d1, a, d0, tmp);
      double ead = tmp[0];
      double bd = sda*orient2dWithBound (d1, b, d0, tmp);
      double ebd = tmp[0];
      double dc = ac - bc;
      double edc = eac + ebc + EPS*Math.abs(dc);
      double dd = ad - bd;
      double edd = ead + ebd + EPS*Math.abs(dd);
      double l = ac*dd;
      double r = ad*dc;
      double el = Math.abs(ac)*edd + Math.abs(dd)*eac + eac*edd;
      double er = Math.abs(ad)*edc + Math.abs(dc)*ead + ead*edc;
      double diff = l - r;
      double ebound =
         2*(el + er + 2*EPS*(Math.abs(l) + Math.abs(r)) + Double.MIN_NORMAL);
      if (diff > ebound) {
         return 1;
      }
      else if (-diff > ebound) {
         return -1;
      }
      // exact computation
      BigDecimal acx = orient2dBig (c0, c1, a);
      BigDecimal bcx = orient2dBig (c0, c1, b);
      BigDecimal adx = orient2dBig (d0, d1, a);
      BigDecimal bdx = orient2dBig (d0, d1, b);
      BigDecimal lx = acx.multiply (adx.subtract (bdx));
      BigDecimal rx = adx.multiply (acx.subtract (bcx));
      return sca*sda*lx.compareTo (rx);
   }

   /**
    * Computes the orientation determinant of a, b, c in floating point,
    * relative to c, and stores a bound on its absolute error in ebnd[0].
    */
   private static double orient2dWithBound (
      Vector2d a, Vector2d b, Vector2d c, double[] ebnd) {
      double detleft = (a.x-c.x)*(b.y-c.y);
      double detright = (a.y-c.y)*(b.x-c.x);
      ebnd[0] = ORIENT2D_ERR*(Math.abs(detleft) + Math.abs(detright));
      return detleft - detright;
   }

   /**
    * Computes, in floating point, the point x where segment (a,b) crosses
    * the line through (c0,c1). The point is interpolated from whichever
    * endpoint is nearer, and is clamped to lie within the segment. If the
    * segment and line are (numerically) parallel, the midpoint of the
    * segment is returned.
    *
    * @param x returns the crossing point
    * @return the parameter t of x along the segment, with t = 0 at a and t
    * = 1 at b
    */
   public static double crossingPoint2d (
      Vector2d x, Vector2d a, Vector2d b, Vector2d c0, Vector2d c1) {
      // orient(c0,c1,p), evaluated relative to c0 to reduce cancellation
      double oa = orient2dFast (c1.x, c1.y, a.x, a.y, c0.x, c0.y);
      double ob = orient2dFast (c1.x, c1.y, b.x, b.y, c0.x, c0.y);
      double den = oa - ob;
      double t;
      if (den == 0) {
         t = 0.5;
      }
      else {
         t = Math.max (0.0, Math.min (1.0, oa/den));
      }
      if (t <= 0.5) {
         x.x = a.x + t*(b.x-a.x);
         x.y = a.y + t*(b.y-a.y);
      }
      else {
         double s = 1-t;
         x.x = b.x + s*(a.x-b.x);
         x.y = b.y + s*(a.y-b.y);
      }
      return t;
   }

}
