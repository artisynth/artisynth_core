package maspack.geometry;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Random;

import maspack.util.*;
import maspack.matrix.*;


public class RobustPredsTest extends UnitTest {

   boolean verbose;
   
   void segmentTriangleTest() {

      Vector3d ps0 = new Vector3d (0.0, 0.0, -1.75);
      Vector3d ps1 = new Vector3d (0.0, 0.0, 2.05);
      Vector3d pt10 = new Vector3d (0.0, 0.0, 0.8999999999999999);
      Vector3d pt5 = new Vector3d (-1.2, -1.4695761589768238E-16, 0.6);
      Vector3d pt4 = new Vector3d (7.347880794884119E-17, -1.2, 0.6);
      Vector3d pt7 = new Vector3d (1.2, 0.0, 0.6);
      Vector3d pt9 = new Vector3d (7.347880794884119E-17, 1.2, 0.6);
      Vector3d pt11 = new Vector3d (0.0, 0.0, -0.6);
      Vector3d pt2 = new Vector3d (-1.2, -1.4695761589768238E-16, -0.6);
      Vector3d pt8 = new Vector3d (7.347880794884119E-17, 1.2, -0.6);
      Point3d ipnt = new Point3d();
      int rc;

      rc = RobustPreds.intersectSegmentTriangle (
         ipnt, 0, ps0, 1, ps1, 10, pt10, 5, pt5, 4, pt4);
      checkEquals ("intersectSegmentTriangle result", rc, 0);
      if (verbose) {
         System.out.println ("0 rc=" + rc);
      }
      rc = RobustPreds.intersectSegmentTriangle (
         ipnt, 0, ps0, 1, ps1, 10, pt10, 4, pt4, 7, pt7);
      checkEquals ("intersectSegmentTriangle result", rc, 0);
      if (verbose) {
         System.out.println ("1 rc=" + rc);
      }
      rc = RobustPreds.intersectSegmentTriangle (
         ipnt, 0, ps0, 1, ps1, 10, pt10, 7, pt7, 9, pt9);
      checkEquals ("intersectSegmentTriangle result", rc, 0);
      if (verbose) {
         System.out.println ("2 rc=" + rc);
      }
      rc = RobustPreds.intersectSegmentTriangle (
         ipnt, 0, ps0, 1, ps1, 10, pt10, 9, pt9, 5, pt5);
      //checkEquals ("intersectSegmentTriangle result=", rc, 0x51);
      if (verbose) {
         System.out.println ("3 rc=" + rc);
      }
   }

   void specialTest() {
      
      Point3d pnt = new Point3d();
      int res;

      double[] vals0 = new double[] {
         91, -2.220446049250313E-16, 2.5, 1.1796119636642288E-16,
         79, 0.0, 1.5, 7.632783294297951E-17,
         27, -0.7142857142857144, 2.0, 1.5662074811676317E-16,
         19, -0.7142857142857142, 0.6666666666666665, 1.0110959688550534E-16,
         28, 0.7142857142857142, 2.0, 3.766828119263923E-17,
      };

      double[] vals1 = new double[] {
         102, -1.0000000000000016, 1.5000000000000009, 0.4999999999999998,
         85, -1.000000000000001, 0.5000000000000006, -0.5000000000000003,
         48, -1.0000000000000018, 2.0000000000000013, -3.608224830031759E-16,
         37, -1.0000000000000013, 1.0000000000000007, -2.498001805406602E-16,
         49, -7.771561172376096E-16, 2.000000000000001, -1.6653345369377348E-16
      };

      double[] vals2 = new double[] {
         78, 1.5000000000000004, -5.134781488891349E-16, -5.551115123125783E-17,
         66, 0.5000000000000003, -3.191891195797325E-16, -5.551115123125783E-17,
         27, 1.6653345369377348E-16, -2.220446049250313E-16, -5.551115123125783E-17,
         17, 1.0000000000000007, -1.0000000000000009, -1.5265566588595902E-16,
         28, 1.0000000000000004, -4.163336342344337E-16, -5.551115123125783E-17,
      };

      double[] vals3 = new double[] {
         43, -1.9617481518875979, 1.8009297843138277, -3.484728483100079,
         49, -0.5334841619041738, 2.390022449434669, -2.214662537728642,
         20, -1.965916506803723, 1.802750915928569, -3.480857516088048,
         13, 2.347757815478261, 9.00049825608733, -2.2220298596860473,
         14, 2.331384503194007, 3.5645637796602996, 0.3177237273055801,
      };

      Point3d chk = new Point3d (
         -1.1102230246251565E-16, 2.0, 9.71445146547012E-17);

      for (double[] vals : new double[][] { vals0, vals0, vals0, vals0 }) {
         res = RobustPreds.jniIntersectSegmentTriangle (
            (int)vals[0], vals[1], vals[2], vals[3], 
            (int)vals[4], vals[5], vals[6], vals[7], 
            (int)vals[8], vals[9], vals[10], vals[11], 
            (int)vals[12], vals[13], vals[14], vals[15], 
            (int)vals[16], vals[17], vals[18], vals[19], pnt);

         checkEquals (
            "jniIntersectSegmentTriangle: result", res, 0x41);
         checkEquals (
            "jniIntersectSegmentTriangle: intersection point", pnt, chk);

         if (verbose) {
            System.out.printf ("res=%x\n", res);
            System.out.println ("pnt=" + pnt);
         }
      }

   }

   void directJniTests() {
      Vector3d p0 = new Vector3d (1, 0, 0);
      Vector3d p1 = new Vector3d (-1, 1, 0);
      Vector3d p2 = new Vector3d (-1, -1, 0);
      double volume[] = new double[1];

      Vector3d p3 = new Vector3d (-1, 0, 0);
      int result =
         RobustPreds.jniOrient3d (
            1, p0.x, p0.y, p0.z, 2, p1.x, p1.y, p1.z, 3, p2.x, p2.y, p2.z, 4,
            p3.x, p3.y, p3.z);
      checkEquals ("orient result", result, 1);
      if (verbose) {
         System.out.println ("orient result=" + result);
      }
      
      result =
         RobustPreds.jniOrient3d (
            1, 0, 0, 0, 
            2, 1, 0, 0, 
            3, 0, 1, 0, 
            4, 0, 0, 1e-10);
      checkEquals ("orient result", result, 0);
      checkEquals ("orient volume", volume[0], 0.0);
      if (verbose) {
         System.out.println ("orient result=" + result + " volume=" + volume[0]);
      }

      result =
         RobustPreds.jniOrient3d (
            1, 1, 0, 0,  2, 0, 1, 0,  3, 0, 0, 1,  4, 0, 0, 0);

      checkEquals ("simple orient result", result, 1);
      if (verbose) {
         System.out.println ("simple orient result=" + result);
      }

      Vector3d a = new Vector3d (0, 0, 1);
      Vector3d b = new Vector3d (0, 0, -2);
      Vector3d c0 = new Vector3d (1, 0, 0);
      Vector3d c1 = new Vector3d (-1, 1, 0);
      Vector3d c2 = new Vector3d (-1, -1, 0);
      Vector3d d0 = new Vector3d (1, 0, -1);
      Vector3d d1 = new Vector3d (-1, 1, -1);
      Vector3d d2 = new Vector3d (-1, -1, -1);

      Point3d ipnt = new Point3d();
      Point3d ichk = new Point3d (0, 0, 1.1102230246251565E-16);
      result =
         RobustPreds.jniIntersectSegmentTriangle (
            1, a.x, a.y, a.z, 2, b.x, b.y, b.z, 3, c0.x, c0.y, c0.z, 4, c1.x,
            c1.y, c1.z, 5, c2.x, c2.y, c2.z, ipnt);
      checkEquals ("jniIntersectSegmentTriangle result", result, 3);
      checkEquals ("jniIntersectSegmentTriangle ipnt", ipnt, ichk);
      if (verbose) {
         System.out.println (
            "jniIntersectSegmentTriangle result=" + result + " ipnt=" + ipnt);
      }
      ichk = new Point3d (0, 0, -0.9999999999999999);
      result =
         RobustPreds.jniIntersectSegmentTriangle (
            1, a.x, a.y, a.z, 2, b.x, b.y, b.z, 6, d0.x, d0.y, d0.z, 7, d1.x,
            d1.y, d1.z, 8, d2.x, d2.y, d2.z, ipnt);
      checkEquals ("jniIntersectSegmentTriangle result", result, 3);
      checkEquals ("jniIntersectSegmentTriangle ipnt", ipnt, ichk);
      if (verbose) {
         System.out.println (
            "jniIntersectSegmentTriangle result=" + result + " ipnt=" + ipnt);
      }

      result =
         RobustPreds.jniClosestIntersection (
            a.x, a.y, a.z, b.x, b.y, b.z, c0.x, c0.y, c0.z, c1.x, c1.y, c1.z,
            c2.x, c2.y, c2.z, d0.x, d0.y, d0.z, d1.x, d1.y, d1.z, d2.x, d2.y,
            d2.z);
      checkEquals ("jniClosestIntersection result", result, -1);
      if (verbose) {
         System.out.println ("jniClosestIntersection result=" + result);
      }
   }

   public void fail(String msg) {
      throw new RuntimeException(msg);
   }

   boolean intersectSegmentTriangle (Point3d s0, Point3d s1, Face face) {
      return RobustPreds.intersectSegmentTriangle (
         null, s0, s1, face, 0, /*worldCoords=*/false) > 0;
   }

   /**
    *   1: __ \ __
    *         /
    */
   public void testEdgeThrough() {
      PolygonalMesh mesh = new PolygonalMesh();
      Vertex3d v0 = mesh.addVertex(-1, 0, 0);
      Vertex3d v1 = mesh.addVertex(0, 1, 0);
      Vertex3d v2 = mesh.addVertex(0, -1, 0);
      Vertex3d v3 = mesh.addVertex(1, 0, 0);
      mesh.addFace(v0, v1, v2);
      mesh.addFace(v2, v1, v3);
      
      
      // segment for intersection
      Point3d s0 = new Point3d(0, 0, -1);
      Point3d s1 = new Point3d(0, 0, 1);
      
      int isects = 0;
      for (Face face : mesh.getFaces()) {
         if (intersectSegmentTriangle(s0, s1, face)) {
            ++isects;
         }
      }
      if (verbose) {
         System.out.println("Testing through edge");
         System.out.println("    intersections: " + isects);
      }
      if (isects != 1) {
         throw new TestException("through edge test failed!");
      }
      
   }
   
   /**
    *   0: __ \/ __,  ______ 
    *                   /\
    *         
    */
   public void testEdgeTangent() {
      PolygonalMesh mesh = new PolygonalMesh();
      Vertex3d v0 = mesh.addVertex(-1, 0, -1);
      Vertex3d v1 = mesh.addVertex(0, 1, 0);
      Vertex3d v2 = mesh.addVertex(0, -1, 0);
      Vertex3d v3 = mesh.addVertex(-1, 0, 1);
      mesh.addFace(v0, v1, v2);
      mesh.addFace(v2, v1, v3);
      
      // segment for intersection
      Point3d s0 = new Point3d(0, 0, -1);
      Point3d s1 = new Point3d(0, 0, 1);
      
      int isects = 0;
      for (Face face : mesh.getFaces()) {
         if (intersectSegmentTriangle(s0, s1, face)) {
            ++isects;
         }
      }
      if (verbose) {
         System.out.println("Testing tangent edge");
         System.out.println("    intersections: " + isects);
      }
      if( (isects%2) != 0) {
         throw new TestException("tangent edge test failed");
      }
      
      // flip around
      v0.getPosition().set(1, 0, 1);
      v3.getPosition().set(1, 0, -1);
      
      int isects2 = 0;
      for (Face face : mesh.getFaces()) {
         if (intersectSegmentTriangle(s0, s1, face)) {
            ++isects2;
         }
      }
      if (verbose) {
         System.out.println("    intersections: " + isects2);
      }
      if ((isects2%2) != 0) {
         throw new TestException("tangent edge test failed");
      }
      
      
   }
   
   /**
    * 1: __|_____
    *         |
    * 
    */
   public void testCoplanarFaceThrough() {
      PolygonalMesh mesh = new PolygonalMesh();
      Vertex3d v0 = mesh.addVertex(-1, 0, 0);
      Vertex3d v1 = mesh.addVertex(0, 1, 0);
      Vertex3d v2 = mesh.addVertex(0, -1, 0);
      Vertex3d v3 = mesh.addVertex(0, 1, 1);
      Vertex3d v4 = mesh.addVertex(0, -1, 1);
      Vertex3d v5 = mesh.addVertex(1, 0, 1);
      
      mesh.addFace(v0, v1, v2);
      mesh.addFace(v3, v2, v1);
      mesh.addFace(v2, v3, v4);
      mesh.addFace(v4, v3, v5);
      
      // segment for intersection
      Point3d s0 = new Point3d(0, 0, -1);
      Point3d s1 = new Point3d(0, 0, 1);
      
      int isects = 0;
      for (Face face : mesh.getFaces()) {
         if (intersectSegmentTriangle(s0, s1, face)) {
            ++isects;
         }
      }
      if (verbose) {
         System.out.println("Testing coplanar face through");
         System.out.println("    intersections: " + isects);
      }
      if( (isects%2) != 1) {
         throw new TestException("coplanar face through test failed");
      }
      
   }
   
   /**
    * 1: __|__|___
    *         
    * 
    */
   public void testCoplanarFaceTangent() {
      PolygonalMesh mesh = new PolygonalMesh();
      Vertex3d v0 = mesh.addVertex(-1, 0, 0);
      Vertex3d v1 = mesh.addVertex(0, 1, 0);
      Vertex3d v2 = mesh.addVertex(0, -1, 0);
      Vertex3d v3 = mesh.addVertex(0, 1, 1);
      Vertex3d v4 = mesh.addVertex(0, -1, 1);
      Vertex3d v5 = mesh.addVertex(-1, 0, 1);
      
      mesh.addFace(v0, v1, v2);
      mesh.addFace(v3, v2, v1);
      mesh.addFace(v2, v3, v4);
      mesh.addFace(v4, v3, v5);
      
      // segment for intersection
      Point3d s0 = new Point3d(0, 0, -2);
      Point3d s1 = new Point3d(0, 0, 2);
      
      int isects = 0;
      for (Face face : mesh.getFaces()) {
         if (intersectSegmentTriangle(s0, s1, face)) {
            ++isects;
         }
      }
      if (verbose) {
         System.out.println("Testing coplanar face tangent");
         System.out.println("    intersections: " + isects);
      }
      if ( (isects%2) != 0) {
         throw new TestException("coplanar face tangent test failed");
      }
      
   }
   
   public void testVertexTangent() {
      PolygonalMesh mesh = new PolygonalMesh();
      Vertex3d v0 = mesh.addVertex(-1, -1, -1);
      Vertex3d v1 = mesh.addVertex(-1,  1, -1);
      Vertex3d v2 = mesh.addVertex(-1,  1,  1);
      Vertex3d v3 = mesh.addVertex(-1, -1,  1);
      Vertex3d v4 = mesh.addVertex( 0,  0,  0);
      
      mesh.addFace(v4, v0, v1);
      mesh.addFace(v4, v1, v2);
      mesh.addFace(v4, v2, v3);
      mesh.addFace(v4, v3, v0);
      
      // segment for intersection
      Point3d s0 = new Point3d(0, 0,-2);
      Point3d s1 = new Point3d(0, 0, 2);
      
      int isects = 0;
      for (Face face : mesh.getFaces()) {
         if (intersectSegmentTriangle(s0, s1, face)) {
            ++isects;
            System.out.println("intersects face " + face.getIndex());
         }
      }
      if (verbose) {
         System.out.println("Testing vertex tangent");
         System.out.println("    intersections: " + isects);
      }
      if ((isects % 2) != 0) {
         // throw new TestException("vertex tangent test failed!");
      }
      
   }
   
   public void testVertexThrough() {
      
      PolygonalMesh mesh = new PolygonalMesh();
      Vertex3d v0 = mesh.addVertex(-1, -1, 0);
      Vertex3d v1 = mesh.addVertex(-1, 1, 0);
      Vertex3d v2 = mesh.addVertex(1, 1, 0);
      Vertex3d v3 = mesh.addVertex(1, -1, 0);
      Vertex3d v4 = mesh.addVertex(0, 0, 0);
      
      mesh.addFace(v4, v0, v1);
      mesh.addFace(v4, v1, v2);
      mesh.addFace(v4, v2, v3);
      mesh.addFace(v4, v3, v0);
      
      // segment for intersection
      Point3d s0 = new Point3d(0, 0, -2);
      Point3d s1 = new Point3d(0, 0, 2);
      
      int isects = 0;
      for (Face face : mesh.getFaces()) {
         if (intersectSegmentTriangle(s0, s1, face)) {
            ++isects;
         }
      }
      if (verbose) {
         System.out.println("Testing vertex through");
         System.out.println("    intersections: " + isects);
      }
      if( (isects%2) != 1) {
         throw new TestException("vertex through test failed");
      }
      
   }
   
   void degeneracyTests() {

      // create several kinds of degeneracies and count intersections
      testEdgeThrough();
      testEdgeTangent();
      testCoplanarFaceThrough();
      testCoplanarFaceTangent();
      testVertexThrough();
      testVertexTangent();
   }

   /**
    * Returns the exact sign of ((p1-p0) x (p2-p0)) . (p3-p0), computed
    * with BigDecimal, which represents every double exactly.
    */
   private static int exactOrientSign (
      double[] p0, double[] p1, double[] p2, double[] p3) {
      java.math.BigDecimal[] a = new java.math.BigDecimal[3];
      java.math.BigDecimal[] b = new java.math.BigDecimal[3];
      java.math.BigDecimal[] c = new java.math.BigDecimal[3];
      for (int i=0; i<3; i++) {
         java.math.BigDecimal o = new java.math.BigDecimal (p0[i]);
         a[i] = new java.math.BigDecimal (p1[i]).subtract (o);
         b[i] = new java.math.BigDecimal (p2[i]).subtract (o);
         c[i] = new java.math.BigDecimal (p3[i]).subtract (o);
      }
      java.math.BigDecimal det =
         c[0].multiply (a[1].multiply(b[2]).subtract (a[2].multiply(b[1])))
         .add (
         c[1].multiply (a[2].multiply(b[0]).subtract (a[0].multiply(b[2]))))
         .add (
         c[2].multiply (a[0].multiply(b[1]).subtract (a[1].multiply(b[0]))));
      return det.signum();
   }

   /**
    * Same determinant, evaluated naively in double precision.
    */
   private static int naiveOrientSign (
      double[] p0, double[] p1, double[] p2, double[] p3) {
      double ax = p1[0]-p0[0], ay = p1[1]-p0[1], az = p1[2]-p0[2];
      double bx = p2[0]-p0[0], by = p2[1]-p0[1], bz = p2[2]-p0[2];
      double cx = p3[0]-p0[0], cy = p3[1]-p0[1], cz = p3[2]-p0[2];
      double det =
         cx*(ay*bz-az*by) + cy*(az*bx-ax*bz) + cz*(ax*by-ay*bx);
      return det > 0 ? 1 : (det < 0 ? -1 : 0);
   }

   /**
    * Tests the native orient3d on nearly degenerate inputs, where the
    * predicate must fall through to Shewchuk's exact arithmetic: points that
    * lie on a triangle's plane up to double rounding, perturbed by a few
    * units in the last place. Each result is checked against the exact sign
    * of the orientation determinant (cases where that is exactly zero are
    * skipped, since the outcome is then decided by the Simulation of
    * Simplicity tie-break).
    *
    * <p>This is sensitive to how the native library was compiled: if the
    * compiler fuses multiplies and adds into FMA instructions (which clang
    * does by default on arm64), the error-free transformations the exact
    * arithmetic relies on are no longer exact, and wrong signs result. The
    * library must therefore be built with -ffp-contract=off.
    */
   void nearDegenerateOrient3dTest() {
      java.util.Random rand = new java.util.Random (0x5eed);
      int numTriangles = 200;
      int maxUlps = 3;
      int numCases = 0;
      int numExactZero = 0;
      int numMismatches = 0;
      int numNaiveWrong = 0;
      String firstMismatch = null;

      double[] p0 = new double[3];
      double[] p1 = new double[3];
      double[] p2 = new double[3];
      double[] q = new double[3];
      double[] p3 = new double[3];
      for (int t=0; t<numTriangles; t++) {
         // vary the scale and offset, so that coordinates have many
         // different exponents
         double scale = Math.pow (10, rand.nextInt (7) - 3);
         double offset = scale*(rand.nextDouble()*20 - 10);
         for (int i=0; i<3; i++) {
            p0[i] = offset + scale*(2*rand.nextDouble() - 1);
            p1[i] = offset + scale*(2*rand.nextDouble() - 1);
            p2[i] = offset + scale*(2*rand.nextDouble() - 1);
         }
         // point on the plane of (p0, p1, p2), up to double rounding
         double s = rand.nextDouble();
         double r = rand.nextDouble();
         for (int i=0; i<3; i++) {
            q[i] = p0[i] + s*(p1[i]-p0[i]) + r*(p2[i]-p0[i]);
         }
         for (int dx=-maxUlps; dx<=maxUlps; dx++) {
            for (int dy=-maxUlps; dy<=maxUlps; dy++) {
               for (int dz=-maxUlps; dz<=maxUlps; dz++) {
                  p3[0] = q[0] + dx*Math.ulp (q[0]);
                  p3[1] = q[1] + dy*Math.ulp (q[1]);
                  p3[2] = q[2] + dz*Math.ulp (q[2]);
                  int exact = exactOrientSign (p0, p1, p2, p3);
                  numCases++;
                  if (exact == 0) {
                     numExactZero++;
                     continue;
                  }
                  if (naiveOrientSign (p0, p1, p2, p3) != exact) {
                     numNaiveWrong++;
                  }
                  // 1 means p3 is below the plane, i.e. a negative determinant
                  int result = RobustPreds.jniOrient3d (
                     0, p0[0], p0[1], p0[2], 1, p1[0], p1[1], p1[2],
                     2, p2[0], p2[1], p2[2], 3, p3[0], p3[1], p3[2]);
                  if (result != (exact < 0 ? 1 : 0)) {
                     if (firstMismatch == null) {
                        firstMismatch = String.format (
                           "p0=(%a,%a,%a) p1=(%a,%a,%a) p2=(%a,%a,%a) " +
                           "p3=(%a,%a,%a): exact sign %d, orient3d %d",
                           p0[0], p0[1], p0[2], p1[0], p1[1], p1[2],
                           p2[0], p2[1], p2[2], p3[0], p3[1], p3[2],
                           exact, result);
                     }
                     numMismatches++;
                  }
               }
            }
         }
      }
      if (verbose) {
         System.out.println (
            "near-degenerate orient3d: " + numCases + " cases, " +
            numExactZero + " exactly coplanar (skipped), " +
            numNaiveWrong + " wrong in naive double arithmetic, " +
            numMismatches + " wrong in orient3d");
      }
      if (numMismatches > 0) {
         throw new TestException (
            "orient3d gave the wrong sign for " + numMismatches + " of " +
            (numCases-numExactZero) + " nearly degenerate cases " +
            "(native library built with FMA contraction?). First: " +
            firstMismatch);
      }
   }


   // ---------------- 2D predicate tests ----------------

   private Random myRand = new Random (0x5eed);

   private static int bigOrient (Vector2d a, Vector2d b, Vector2d c) {
      return RobustPreds.orient2dBig (a, b, c).signum();
   }

   /**
    * Returns a point near p, offset by k units in the last place in x and
    * y, with k random in [-nulp,nulp]. Zero coordinates are not changed.
    */
   private Point2d ulpPerturb (Vector2d p, int nulp) {
      double x = p.x;
      double y = p.y;
      int kx = myRand.nextInt (2*nulp+1) - nulp;
      int ky = myRand.nextInt (2*nulp+1) - nulp;
      // don't perturb zeros, which would create denormalized values that
      // violate the no-underflow assumption
      if (x == 0) {
         kx = 0;
      }
      if (y == 0) {
         ky = 0;
      }
      for (int i=0; i<Math.abs(kx); i++) {
         x = kx > 0 ? Math.nextUp(x) : Math.nextDown(x);
      }
      for (int i=0; i<Math.abs(ky); i++) {
         y = ky > 0 ? Math.nextUp(y) : Math.nextDown(y);
      }
      return new Point2d (x, y);
   }

   private Point2d randomPoint (double scale) {
      return new Point2d (
         scale*(2*myRand.nextDouble()-1), scale*(2*myRand.nextDouble()-1));
   }

   /**
    * Returns a point near the line (a,b), at parameter t, rounded to double
    * precision and optionally perturbed by a few ulps.
    */
   private Point2d nearLinePoint (Vector2d a, Vector2d b, double t, int nulp) {
      Point2d p = new Point2d (a.x + t*(b.x-a.x), a.y + t*(b.y-a.y));
      return nulp > 0 ? ulpPerturb (p, nulp) : p;
   }

   private void checkOrient (Vector2d a, Vector2d b, Vector2d c) {
      int chk = bigOrient (a, b, c);
      int res = RobustPreds.orient2d (a, b, c);
      if (res != chk) {
         throw new TestException (
            "orient2d("+a+", "+b+", "+c+")="+res+", expected "+chk);
      }
      res = RobustPreds.orient2dExact (a.x, a.y, b.x, b.y, c.x, c.y);
      if (res != chk) {
         throw new TestException (
            "orient2dExact("+a+", "+b+", "+c+")="+res+", expected "+chk);
      }
      // orientation is invariant under cyclic permutation and reverses
      // under swaps
      if (RobustPreds.orient2d (b, c, a) != chk ||
          RobustPreds.orient2d (c, a, b) != chk ||
          RobustPreds.orient2d (b, a, c) != -chk) {
         throw new TestException (
            "orient2d("+a+", "+b+", "+c+") inconsistent under permutation");
      }
   }

   void orient2dTest() {
      int ntests = 20000;
      int nzero = 0;
      for (int i=0; i<ntests; i++) {
         double scale = Math.pow (10, myRand.nextInt(7)-3);
         Point2d a = randomPoint (scale);
         Point2d b = randomPoint (scale);
         // random, near-collinear, and exactly-on-the-rounded-line points
         checkOrient (a, b, randomPoint (scale));
         double t = 3*myRand.nextDouble()-1;
         checkOrient (a, b, nearLinePoint (a, b, t, 0));
         checkOrient (a, b, nearLinePoint (a, b, t, 1));
         checkOrient (a, b, nearLinePoint (a, b, t, 4));
         if (bigOrient (a, b, nearLinePoint (a, b, t, 0)) == 0) {
            nzero++;
         }
      }
      // exactly collinear points: small integers and dyadic fractions, as
      // well as axis-aligned and repeated points
      for (int i=0; i<ntests; i++) {
         double s = Math.pow (2, myRand.nextInt(20)-10);
         int ax = myRand.nextInt(21)-10, ay = myRand.nextInt(21)-10;
         int dx = myRand.nextInt(7)-3, dy = myRand.nextInt(7)-3;
         int k1 = myRand.nextInt(9)-4, k2 = myRand.nextInt(9)-4;
         Point2d a = new Point2d (s*ax, s*ay);
         Point2d b = new Point2d (s*(ax+k1*dx), s*(ay+k1*dy));
         Point2d c = new Point2d (s*(ax+k2*dx), s*(ay+k2*dy));
         checkOrient (a, b, c);
         checkEquals ("orient2d of collinear points",
                      RobustPreds.orient2d (a, b, c), 0);
         checkOrient (a, b, ulpPerturb (c, 1));
      }
      // Shewchuk's classic example: a grid of points near (0.5,0.5),
      // tested against the line through (12,12) and (24,24)
      Point2d q = new Point2d (12, 12);
      Point2d r = new Point2d (24, 24);
      for (int i=0; i<64; i++) {
         for (int j=0; j<64; j++) {
            Point2d p = new Point2d (0.5 + i*0x1p-53, 0.5 + j*0x1p-53);
            checkOrient (p, q, r);
         }
      }
      if (verbose) {
         System.out.println (
            "orient2dTest: " + nzero + " rounded line points were exact");
      }
   }

   void intersectSegments2dTest() {
      Point2d p00 = new Point2d (0, 0);
      Point2d p20 = new Point2d (2, 0);
      Point2d p40 = new Point2d (4, 0);
      Point2d p60 = new Point2d (6, 0);
      Point2d p22 = new Point2d (2, 2);
      Point2d p2m = new Point2d (2, -2);
      Point2d p11 = new Point2d (1, 1);
      Point2d p33 = new Point2d (3, 3);
      Point2d p02 = new Point2d (0, 2);
      Point2d p42 = new Point2d (4, 2);

      int DISJ = RobustPreds.SEG_DISJOINT;
      int CROSS = RobustPreds.SEG_CROSSING;
      int TOUCH = RobustPreds.SEG_TOUCHING;
      int COLL = RobustPreds.SEG_COLLINEAR;

      Point2d[][] segs = new Point2d[][] {
         // a, b, c, d
         { p00, p40, p22, p2m },  // proper crossing
         { p00, p40, p20, p22 },  // T-junction: c on ab
         { p00, p40, p40, p42 },  // shared endpoint
         { p00, p40, p22, p42 },  // disjoint (parallel)
         { p00, p40, p11, p33 },  // disjoint (diverging)
         { p00, p40, p20, p60 },  // collinear overlap
         { p00, p20, p20, p40 },  // collinear, touching at endpoint
         { p00, p20, p40, p60 },  // collinear, disjoint
         { p00, p40, p40, p00 },  // identical, reversed
         { p00, p22, p02, p20 },  // diagonals crossing at (1,1)
         { p00, p22, p11, p20 },  // c at the midpoint of ab
         { p00, p22, p33, p42 },  // c on the line beyond b
      };
      int[] expected = new int[] {
         CROSS, TOUCH, TOUCH, DISJ, DISJ, COLL, COLL, DISJ, COLL, CROSS,
         TOUCH, DISJ
      };
      for (int i=0; i<segs.length; i++) {
         Point2d[] s = segs[i];
         // the relation is symmetric in the segments and their directions
         int[] res = new int[] {
            RobustPreds.intersectSegments2d (s[0], s[1], s[2], s[3]),
            RobustPreds.intersectSegments2d (s[1], s[0], s[2], s[3]),
            RobustPreds.intersectSegments2d (s[2], s[3], s[0], s[1]),
            RobustPreds.intersectSegments2d (s[3], s[2], s[1], s[0]),
         };
         for (int k=0; k<res.length; k++) {
            checkEquals ("intersectSegments2d case "+i+" variant "+k,
                         res[k], expected[i]);
         }
      }
      // random segments, checked against a BigDecimal evaluation
      for (int i=0; i<20000; i++) {
         Point2d a = randomPoint (1);
         Point2d b = randomPoint (1);
         Point2d c, d;
         if (myRand.nextBoolean()) {
            c = randomPoint (1);
            d = randomPoint (1);
         }
         else {
            // nearly through a point of ab
            c = nearLinePoint (a, b, myRand.nextDouble(), myRand.nextInt(3));
            d = randomPoint (1);
         }
         int o1 = bigOrient (a, b, c), o2 = bigOrient (a, b, d);
         int o3 = bigOrient (c, d, a), o4 = bigOrient (c, d, b);
         int chk;
         if (o1 == 0 && o2 == 0) {
            chk = -1; // collinear random segments are not expected
         }
         else if (o1*o2 > 0 || o3*o4 > 0) {
            chk = DISJ;
         }
         else if (o1*o2*o3*o4 != 0) {
            chk = CROSS;
         }
         else {
            chk = TOUCH;
         }
         checkEquals ("intersectSegments2d random",
                      RobustPreds.intersectSegments2d (a, b, c, d), chk);
      }
      checkEquals ("onSegment2d", RobustPreds.onSegment2d (p11,p00,p22), true);
      checkEquals ("onSegment2d", RobustPreds.onSegment2d (p22,p00,p22), true);
      checkEquals ("onSegment2d", RobustPreds.onSegment2d (p33,p00,p22), false);
      checkEquals ("onSegment2d", RobustPreds.onSegment2d (p20,p00,p22), false);
   }

   /**
    * Reference for compareCrossingsAlong2d: computes both crossing
    * parameters to 200 digits and compares them.
    */
   private int compareCrossingsRef (
      Vector2d a, Vector2d b,
      Vector2d c0, Vector2d c1, Vector2d d0, Vector2d d1) {
      MathContext mc = new MathContext (200);
      BigDecimal ac = RobustPreds.orient2dBig (c0, c1, a);
      BigDecimal bc = RobustPreds.orient2dBig (c0, c1, b);
      BigDecimal ad = RobustPreds.orient2dBig (d0, d1, a);
      BigDecimal bd = RobustPreds.orient2dBig (d0, d1, b);
      BigDecimal tc = ac.divide (ac.subtract(bc), mc);
      BigDecimal td = ad.divide (ad.subtract(bd), mc);
      return tc.compareTo (td);
   }

   void compareCrossingsTest() {
      // exact tie: two lines through (2,2) on the segment (0,0)-(4,4)
      Point2d a = new Point2d (0, 0);
      Point2d b = new Point2d (4, 4);
      Point2d c0 = new Point2d (2, 0);
      Point2d c1 = new Point2d (2, 4);
      Point2d d0 = new Point2d (0, 4);
      Point2d d1 = new Point2d (4, 0);
      checkEquals ("compareCrossingsAlong2d tie",
                   RobustPreds.compareCrossingsAlong2d (a,b,c0,c1,d0,d1), 0);
      checkEquals ("compareCrossingsAlong2d tie, reversed line",
                   RobustPreds.compareCrossingsAlong2d (a,b,c1,c0,d0,d1), 0);
      Point2d e0 = new Point2d (3, 0);
      Point2d e1 = new Point2d (3, 4);
      checkEquals ("compareCrossingsAlong2d before",
                   RobustPreds.compareCrossingsAlong2d (a,b,c0,c1,e0,e1), -1);
      checkEquals ("compareCrossingsAlong2d after",
                   RobustPreds.compareCrossingsAlong2d (b,a,c0,c1,e1,e0), 1);
      checkEquals ("compareCrossingToPoint2d",
                   RobustPreds.compareCrossingToPoint2d (
                      a, b, c0, c1, new Point2d(1,1)), 1);
      checkEquals ("compareCrossingToPoint2d",
                   RobustPreds.compareCrossingToPoint2d (
                      a, b, c0, c1, new Point2d(3,3)), -1);
      checkEquals ("compareCrossingToPoint2d",
                   RobustPreds.compareCrossingToPoint2d (
                      a, b, c0, c1, new Point2d(2,2)), 0);
      checkEquals ("comparePointsAlong2d",
                   RobustPreds.comparePointsAlong2d (
                      a, b, new Point2d(1,1), new Point2d(3,3)), -1);
      checkEquals ("comparePointsAlong2d",
                   RobustPreds.comparePointsAlong2d (
                      b, a, new Point2d(1,1), new Point2d(3,3)), 1);

      int ntests = 20000;
      int nties = 0;
      int nsame = 0;
      for (int i=0; i<ntests; i++) {
         double scale = Math.pow (10, myRand.nextInt(5)-2);
         a = randomPoint (scale);
         b = randomPoint (scale);
         // line c through a random point x of ab
         Point2d x = nearLinePoint (a, b, myRand.nextDouble(), 0);
         Point2d dir = randomPoint (scale);
         c0 = new Point2d (x.x - dir.x, x.y - dir.y);
         c1 = new Point2d (x.x + dir.x, x.y + dir.y);
         // line d either random, or through (or very near) x as well
         int mode = myRand.nextInt (3);
         if (mode == 0) {
            Point2d y = nearLinePoint (a, b, myRand.nextDouble(), 0);
            dir = randomPoint (scale);
            d0 = new Point2d (y.x - dir.x, y.y - dir.y);
            d1 = new Point2d (y.x + dir.x, y.y + dir.y);
         }
         else {
            dir = randomPoint (scale);
            Point2d xp = mode == 1 ? x : ulpPerturb (x, 2);
            d0 = new Point2d (xp.x - dir.x, xp.y - dir.y);
            d1 = new Point2d (xp.x + dir.x, xp.y + dir.y);
            if (myRand.nextBoolean()) {
               // nearly the same line as c
               d0 = ulpPerturb (c0, 2);
               d1 = ulpPerturb (c1, 2);
               nsame++;
            }
         }
         if (bigOrient(c0,c1,a)*bigOrient(c0,c1,b) >= 0 ||
             bigOrient(d0,d1,a)*bigOrient(d0,d1,b) >= 0) {
            continue; // preconditions not met
         }
         int chk = compareCrossingsRef (a, b, c0, c1, d0, d1);
         if (chk == 0) {
            nties++;
         }
         int res = RobustPreds.compareCrossingsAlong2d (a, b, c0, c1, d0, d1);
         if (res != chk) {
            throw new TestException (
               "compareCrossingsAlong2d("+a+", "+b+", "+c0+", "+c1+", "+
               d0+", "+d1+")="+res+", expected "+chk);
         }
         // antisymmetry and reversal of the segment
         checkEquals ("compareCrossingsAlong2d swapped",
                      RobustPreds.compareCrossingsAlong2d (a,b,d0,d1,c0,c1),
                      -chk);
         checkEquals ("compareCrossingsAlong2d reversed",
                      RobustPreds.compareCrossingsAlong2d (b,a,c0,c1,d0,d1),
                      -chk);
         // crossing point: should be within a few ulps of the true one,
         // relative to the segment size
         Point2d xc = new Point2d();
         RobustPreds.crossingPoint2d (xc, a, b, c0, c1);
         double tol = 1e-12*scale;
         if (Math.abs (RobustPreds.orient2dFast (
                          c0.x, c0.y, c1.x, c1.y, xc.x, xc.y)) >
             tol*c0.distance(c1)) {
            throw new TestException (
               "crossingPoint2d: point "+xc+" not on line ("+c0+", "+c1+")");
         }
      }
      // exact ties and near-ties on a dyadic grid: lines c and d both pass
      // exactly through a point x of segment ab, and line g is d displaced
      // by one grid unit
      for (int i=0; i<ntests; i++) {
         double h = Math.pow (2, myRand.nextInt(20)-10);
         int m = 1 << myRand.nextInt (6);
         int ax = myRand.nextInt(21)-10, ay = myRand.nextInt(21)-10;
         int dx = myRand.nextInt(9)-4, dy = myRand.nextInt(9)-4;
         if (dx == 0 && dy == 0) {
            continue;
         }
         int k = 1 + myRand.nextInt (m*4-1); // x strictly inside ab
         a = new Point2d (h*ax, h*ay);
         b = new Point2d (h*(ax+4*dx), h*(ay+4*dy));
         Point2d x = new Point2d (h*(ax+k*dx/(double)m), h*(ay+k*dy/(double)m));
         int cx = myRand.nextInt(7)-3, cy = myRand.nextInt(7)-3;
         int ex = myRand.nextInt(7)-3, ey = myRand.nextInt(7)-3;
         c0 = new Point2d (x.x - h*cx, x.y - h*cy);
         c1 = new Point2d (x.x + h*cx, x.y + h*cy);
         d0 = new Point2d (x.x - h*ex, x.y - h*ey);
         d1 = new Point2d (x.x + h*ex, x.y + h*ey);
         Point2d g0 = new Point2d (d0.x + h/m, d0.y);
         Point2d g1 = new Point2d (d1.x + h/m, d1.y);
         if (bigOrient(c0,c1,a)*bigOrient(c0,c1,b) >= 0 ||
             bigOrient(d0,d1,a)*bigOrient(d0,d1,b) >= 0) {
            continue;
         }
         checkEquals ("compareCrossingsAlong2d exact tie",
                      RobustPreds.compareCrossingsAlong2d (a,b,c0,c1,d0,d1), 0);
         checkEquals ("compareCrossingToPoint2d exact tie",
                      RobustPreds.compareCrossingToPoint2d (a,b,c0,c1,x), 0);
         nties++;
         if (bigOrient(g0,g1,a)*bigOrient(g0,g1,b) < 0) {
            checkEquals ("compareCrossingsAlong2d near tie",
                         RobustPreds.compareCrossingsAlong2d (
                            a,b,c0,c1,g0,g1),
                         compareCrossingsRef (a,b,c0,c1,g0,g1));
         }
      }
      if (verbose) {
         System.out.println (
            "compareCrossingsTest: " + nties + " exact ties, " +
            nsame + " near-identical lines");
      }
   }

   public void test() {
      // load in the native library
      RobustPreds.initialize();
      degeneracyTests();
      specialTest();
      directJniTests();
      segmentTriangleTest();
      nearDegenerateOrient3dTest();
      orient2dTest();
      intersectSegments2dTest();
      compareCrossingsTest();
      crossDirectionsTest();
   }

   void crossDirectionsTest() {
      for (int i=0; i<20000; i++) {
         double scale = Math.pow (10, myRand.nextInt(5)-2);
         Point2d a1 = randomPoint (scale);
         Point2d b1 = randomPoint (scale);
         Point2d a2 = randomPoint (scale);
         Point2d b2;
         int mode = myRand.nextInt (3);
         if (mode == 0) {
            b2 = randomPoint (scale);
         }
         else {
            // (nearly) parallel or antiparallel to (a1,b1)
            double s = (myRand.nextBoolean() ? 1 : -1)*myRand.nextDouble();
            b2 = new Point2d (a2.x + s*(b1.x-a1.x), a2.y + s*(b1.y-a1.y));
            if (mode == 2) {
               b2 = ulpPerturb (b2, 2);
            }
         }
         BigDecimal dx1 = new BigDecimal(b1.x).subtract(new BigDecimal(a1.x));
         BigDecimal dy1 = new BigDecimal(b1.y).subtract(new BigDecimal(a1.y));
         BigDecimal dx2 = new BigDecimal(b2.x).subtract(new BigDecimal(a2.x));
         BigDecimal dy2 = new BigDecimal(b2.y).subtract(new BigDecimal(a2.y));
         int chk = dx1.multiply(dy2).subtract(dy1.multiply(dx2)).signum();
         checkEquals ("crossDirections2d",
                      RobustPreds.crossDirections2d (a1, b1, a2, b2), chk);
         checkEquals ("crossDirections2d swapped",
                      RobustPreds.crossDirections2d (a2, b2, a1, b1), -chk);
      }
      // exactly parallel, on a dyadic grid
      for (int i=0; i<1000; i++) {
         int dx = myRand.nextInt(9)-4, dy = myRand.nextInt(9)-4;
         int k = myRand.nextInt(7)-3;
         Point2d a1 = new Point2d (myRand.nextInt(9), myRand.nextInt(9));
         Point2d b1 = new Point2d (a1.x+dx, a1.y+dy);
         Point2d a2 = new Point2d (myRand.nextInt(9)*0.25, myRand.nextInt(9));
         Point2d b2 = new Point2d (a2.x+k*dx, a2.y+k*dy);
         checkEquals ("crossDirections2d parallel",
                      RobustPreds.crossDirections2d (a1, b1, a2, b2), 0);
      }
   }

   public static void main (String[] args) {
      RobustPredsTest tester = new RobustPredsTest();

      tester.verbose = false;
      tester.runtest();
   }   

}

