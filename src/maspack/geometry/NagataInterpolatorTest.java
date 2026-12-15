/**
 * Copyright (c) 2014, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import maspack.matrix.*;
import maspack.util.*;

public class NagataInterpolatorTest extends UnitTest {

   NagataInterpolator myInterp = new NagataInterpolator();

   private int INSIDE = NagataInterpolator.INSIDE;

   private int VERTEX_1 = NagataInterpolator.VERTEX_1;
   private int VERTEX_2 = NagataInterpolator.VERTEX_2;
   private int VERTEX_3 = NagataInterpolator.VERTEX_3;

   private int EDGE_1 = NagataInterpolator.EDGE_1;
   private int EDGE_2 = NagataInterpolator.EDGE_2;
   private int EDGE_3 = NagataInterpolator.EDGE_3;

   private double TOL = 1e-14;

   private void testClipCoords (
      double x, double y, double xchk, double ychk, int codeChk) {

      Vector2d svec = new Vector2d (x, y);
      int code = myInterp.clipCoords (svec);
      if (code != codeChk) {
         throw new TestException (
            "clipCoords("+x+","+y+"): code="+code+", expected "+codeChk);
      }
      if (Math.abs(svec.x-xchk) > TOL || Math.abs(svec.y-ychk) > TOL) {
         throw new TestException (
            "clipCoords("+x+","+y+"): new s=("+svec.x+","+svec.y+
            "), expected ("+xchk+","+ychk+")");
      }
      if (Math.abs(svec.y-ychk) > TOL) {
         throw new TestException (
            "clipCoords("+x+","+y+"): new y="+svec.y+", expected "+ychk);
      }
   }

   private void testGradientIsAdmissible (
      double dx, double dy, int code, boolean chk) {

      Vector2d grad = new Vector2d (dx, dy);
      boolean status = myInterp.gradientIsAdmissible (grad, code);
      if (status != chk) {
         throw new TestException (
            "gradientIsAdmissible("+dx+","+dy+","+code+")="+status+
            ", expecting "+chk);
      }
   }

   public void testClipCoords () {
      testClipCoords (0, 0, 0, 0, VERTEX_1);
      testClipCoords (-0.6, .6, 0, 0, VERTEX_1);
      testClipCoords (-0.599999, .600001, 0.000001, 0.000001, EDGE_3);
      testClipCoords (-0.6, .599999, 0, 0, VERTEX_1);
      testClipCoords (0, -.6, 0, 0, VERTEX_1);
      testClipCoords (0.000001, -.6, 0.000001, 0, EDGE_1);
      testClipCoords (-0.000001, -.6, 0, 0, VERTEX_1);
      testClipCoords (-.6, -.6, 0, 0, VERTEX_1);

      testClipCoords (1, 0, 1, 0, VERTEX_2);
      testClipCoords (2, 0, 1, 0, VERTEX_2);
      testClipCoords (2, 0.000001, 1, 0.000001, EDGE_2);
      testClipCoords (2, -0.000001, 1, 0, VERTEX_2);
      testClipCoords (1, -.6, 1, 0, VERTEX_2);
      testClipCoords (0.99999, -.6, 0.99999, 0, EDGE_1);
      testClipCoords (1.000001, -.6, 1, 0, VERTEX_2);
      testClipCoords (1.5, -.5, 1, 0, VERTEX_2);

      testClipCoords (1, 1, 1, 1, VERTEX_3);
      testClipCoords (1.6, 1, 1, 1, VERTEX_3);
      testClipCoords (1.6, 1.000001, 1, 1, VERTEX_3);
      testClipCoords (1.6, 0.999999, 1, 0.999999, EDGE_2);
      testClipCoords (1.6, 1.6, 1, 1, VERTEX_3);
      testClipCoords (0.6, 1.4, 1, 1, VERTEX_3);
      testClipCoords (0.6, 1.400001, 1, 1, VERTEX_3);
      testClipCoords (0.599999, 1.399999, 0.999999, 0.999999, EDGE_3);

      testClipCoords (0.1, -0.6, 0.1, 0, EDGE_1);
      testClipCoords (0.1, 0, 0.1, 0, EDGE_1);
      testClipCoords (1e-8, 0, 1e-8, 0, EDGE_1);
      testClipCoords (1e-8, -1e-8, 1e-8, 0, EDGE_1);
      testClipCoords (1e-8, 0.5e-8, 1e-8, 0.5e-8, INSIDE);

      testClipCoords (1.0, 0.3, 1.0, 0.3, EDGE_2);
      testClipCoords (0.999999, 0.3, 0.999999, 0.3, INSIDE);
      testClipCoords (1.000001, 0.3, 1.0, 0.3, EDGE_2);

      testClipCoords (0.3, 0.3, 0.3, 0.3, EDGE_3);
      testClipCoords (0.299999, 0.300001, 0.3, 0.3, EDGE_3);
      testClipCoords (0.3, 0.299999, 0.3, 0.299999, INSIDE);
      testClipCoords (-0.6, .6, 0, 0, VERTEX_1);

    }

   private void testGradientIsAdmissible () {

      testGradientIsAdmissible (-0.1, 0, VERTEX_1, false);
      testGradientIsAdmissible (-0.1, -0.000001, VERTEX_1, true);
      testGradientIsAdmissible (-0.1, -0.1, VERTEX_1, false);
      testGradientIsAdmissible (-0.1, -0.099999, VERTEX_1, true);
      testGradientIsAdmissible (0, -0.1, VERTEX_1, false);
      testGradientIsAdmissible (0.1, -0.1, VERTEX_1, false);
      testGradientIsAdmissible (-0.1, -0.05, VERTEX_1, true);

      testGradientIsAdmissible (0, -0.1, VERTEX_2, false);
      testGradientIsAdmissible (0.00001, -0.1, VERTEX_2, true);
      testGradientIsAdmissible (0.1, 0, VERTEX_2, false);
      testGradientIsAdmissible (0.1, -0.000001, VERTEX_2, true);
      testGradientIsAdmissible (0.1, -0.1, VERTEX_2, true);
      testGradientIsAdmissible (-0.1, 0.1, VERTEX_2, false);

      testGradientIsAdmissible (0, 0.1, VERTEX_3, false);
      testGradientIsAdmissible (0.000001, 0.1, VERTEX_3, true);
      testGradientIsAdmissible (0.1, 0.1, VERTEX_3, false);
      testGradientIsAdmissible (0.099999, 0.1, VERTEX_3, true);
      testGradientIsAdmissible (0.05, 0.1, VERTEX_3, true);
      testGradientIsAdmissible (-0.05, -0.1, VERTEX_3, false);

      testGradientIsAdmissible (0.0, -1.0, EDGE_1, true);
      testGradientIsAdmissible (0.0, 1.0, EDGE_1, false);

      testGradientIsAdmissible (1.0, 0.0, EDGE_2, true);
      testGradientIsAdmissible (-1.0, 0.0, EDGE_2, false);

      testGradientIsAdmissible (-1.0, 1.0, EDGE_3, true);
      testGradientIsAdmissible (1.0, -1.0, EDGE_3, false);
      testGradientIsAdmissible (-1.0, -1.0, EDGE_3, false);
      testGradientIsAdmissible (-1.00001, -1.0, EDGE_3, true);
      testGradientIsAdmissible (1.0, 1.00001, EDGE_3, true);

   }

   // --- interpolation tests ---

   private boolean myPrintStats = false;

   /**
    * Creates a single-triangle mesh with vertices p0, p1, p2 (CCW about the
    * outward normal) and returns its face.
    */
   private Face createFace (Point3d p0, Point3d p1, Point3d p2) {
      PolygonalMesh mesh = new PolygonalMesh();
      Vertex3d v0 = mesh.addVertex (p0);
      Vertex3d v1 = mesh.addVertex (p1);
      Vertex3d v2 = mesh.addVertex (p2);
      return mesh.addFace (v0, v1, v2);
   }

   /**
    * Interpolates the vertex and normal at barycentric weights (w0, w1, w2)
    * of the face's vertices, using the (eta, zeta) parameterization of
    * NagataInterpolator.
    */
   private void interpolate (
      Point3d pnt, Vector3d nrm, double w1, double w2) {
      double eta = w1 + w2;
      double zeta = w2;
      myInterp.interpolateVertex (pnt, eta, zeta);
      myInterp.interpolateNormal (nrm, eta, zeta);
   }

   /**
    * Barycentric sample points (w1, w2) covering the triangle, including its
    * vertices, edge points and interior points.
    */
   private double[][] samplePoints (int n) {
      double[][] pnts = new double[(n+1)*(n+2)/2][];
      int k = 0;
      for (int i=0; i<=n; i++) {
         for (int j=0; j<=n-i; j++) {
            pnts[k++] = new double[] { i/(double)n, j/(double)n };
         }
      }
      return pnts;
   }

   private double angleDeg (Vector3d u, Vector3d v) {
      return Math.toDegrees (u.angle (v));
   }

   /**
    * Triangles inscribed in a unit sphere, with exact (radial) vertex
    * normals. For this symmetric case the edge curvature coefficients are
    * well conditioned and the patch should approximate the sphere much
    * better than the flat face, reproduce the vertex normals exactly, and
    * have normals close to radial.
    */
   public void testSpherePatches () {
      double maxPntRatio = 0;  // max patch error / flat face error
      double maxNrmErr = 0;    // max normal error (deg)
      Point3d pnt = new Point3d();
      Vector3d nrm = new Vector3d();
      for (int trial=0; trial<100; trial++) {
         // random triangle of size h about a random direction
         double h = RandomGenerator.nextDouble (0.05, 0.3);
         Vector3d c = new Vector3d();
         c.setRandom();
         c.normalize();
         RotationMatrix3d R = new RotationMatrix3d();
         R.setZDirection (c);
         Point3d[] p = new Point3d[3];
         Vector3d[] n = new Vector3d[3];
         for (int i=0; i<3; i++) {
            double ang = 2*Math.PI*i/3 + RandomGenerator.nextDouble (-0.3, 0.3);
            double r = h*RandomGenerator.nextDouble (0.6, 1.0);
            Vector3d u = new Vector3d (r*Math.cos(ang), r*Math.sin(ang), 1);
            u.transform (R);
            u.normalize();
            p[i] = new Point3d (u);
            n[i] = new Vector3d (u);
         }
         Face face = createFace (p[0], p[1], p[2]);
         myInterp.setFace (face, n[0], n[1], n[2]);
         // maximum distance of the flat face from the sphere
         double flatErr = 0;
         double patchErr = 0;
         for (double[] w : samplePoints (10)) {
            interpolate (pnt, nrm, w[0], w[1]);
            patchErr = Math.max (patchErr, Math.abs (pnt.norm()-1));
            Vector3d radial = new Vector3d (pnt);
            radial.normalize();
            maxNrmErr = Math.max (maxNrmErr, angleDeg (nrm, radial));
            Point3d flat = new Point3d();
            flat.combine (1-w[0]-w[1], p[0], w[0], p[1]);
            flat.scaledAdd (w[1], p[2]);
            flatErr = Math.max (flatErr, Math.abs (flat.norm()-1));
         }
         maxPntRatio = Math.max (maxPntRatio, patchErr/flatErr);
         // vertex normals must be reproduced
         double[][] vtxw = new double[][] { {0, 0}, {1, 0}, {0, 1} };
         for (int i=0; i<3; i++) {
            interpolate (pnt, nrm, vtxw[i][0], vtxw[i][1]);
            checkEquals ("vertex "+i+" position", pnt, p[i], 1e-12);
            checkEquals ("vertex "+i+" normal", nrm, n[i], 1e-8);
         }
      }
      if (myPrintStats) {
         System.out.printf (
            "sphere: max patch/flat error=%.4f, max normal err=%.4f deg\n",
            maxPntRatio, maxNrmErr);
      }
      check ("patch error / flat error = "+maxPntRatio, maxPntRatio < 0.1);
      check ("sphere normal error = "+maxNrmErr+" deg", maxNrmErr < 1.0);
   }

   /**
    * Nearly flat triangles whose vertex normals are nearly parallel but are
    * tilted (by a few degrees) relative to the face normal, so that the edges
    * are not perpendicular to the normals. This occurs routinely in fine
    * surface meshes, and makes the antisymmetric part of the edge curvature
    * coefficients nearly singular. The interpolated normals should
    * nonetheless remain close to the face and vertex normals.
    */
   public void testTiltedNormals () {
      double maxExcess = 0;  // max normal deviation beyond the vertex normals
      Point3d pnt = new Point3d();
      Vector3d nrm = new Vector3d();
      Vector3d nface = new Vector3d (0, 0, 1);
      for (int trial=0; trial<1000; trial++) {
         // random triangle in the x-y plane, edge lengths of order 1
         Point3d[] p = new Point3d[3];
         for (int i=0; i<3; i++) {
            double ang = 2*Math.PI*i/3 + RandomGenerator.nextDouble (-0.4, 0.4);
            double r = RandomGenerator.nextDouble (0.5, 1.0);
            p[i] = new Point3d (r*Math.cos(ang), r*Math.sin(ang), 0);
         }
         // common tilt of 1-5 degrees, plus a spread of up to 1 degree
         double tilt = Math.toRadians (RandomGenerator.nextDouble (1, 5));
         double tang = RandomGenerator.nextDouble (0, 2*Math.PI);
         Vector3d[] n = new Vector3d[3];
         double maxVtxDev = 0;
         for (int i=0; i<3; i++) {
            double spread = Math.toRadians (RandomGenerator.nextDouble (0, 1));
            double sang = RandomGenerator.nextDouble (0, 2*Math.PI);
            n[i] = new Vector3d (
               Math.tan(tilt)*Math.cos(tang) + Math.tan(spread)*Math.cos(sang),
               Math.tan(tilt)*Math.sin(tang) + Math.tan(spread)*Math.sin(sang),
               1);
            n[i].normalize();
            maxVtxDev = Math.max (maxVtxDev, angleDeg (n[i], nface));
         }
         Face face = createFace (p[0], p[1], p[2]);
         myInterp.setFace (face, n[0], n[1], n[2]);
         for (double[] w : samplePoints (10)) {
            interpolate (pnt, nrm, w[0], w[1]);
            double excess = angleDeg (nrm, nface) - maxVtxDev;
            maxExcess = Math.max (maxExcess, excess);
         }
      }
      if (myPrintStats) {
         System.out.printf (
            "tilted: max normal deviation beyond vertex normals=%.4f deg\n",
            maxExcess);
      }
      check ("normal deviation beyond vertex normals = "+maxExcess+" deg",
             maxExcess < 1);
   }

   public void test() {
      RandomGenerator.setSeed (0x1234);
      testClipCoords();
      testGradientIsAdmissible();
      testSpherePatches();
      testTiltedNormals();
   }

   public static void main (String[] args) {
      NagataInterpolatorTest tester = new NagataInterpolatorTest();
      for (String arg : args) {
         if (arg.equals ("-stats")) {
            tester.myPrintStats = true;
         }
      }
      tester.runtest();
   }

}