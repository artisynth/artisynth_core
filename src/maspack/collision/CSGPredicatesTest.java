/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Random;

import maspack.geometry.RobustPreds;
import maspack.matrix.Point3d;
import maspack.matrix.Vector3d;
import maspack.util.UnitTest;

/**
 * Tests {@link CSGPredicates}: exact orientation signs against BigDecimal
 * evaluation, agreement of the fast exact paths with the full perturbed
 * expansion, antisymmetry under point transpositions (which holds only if
 * the symbolic perturbation is consistent), resolution of degeneracies by
 * the eps directions, and segment-triangle tests against a float filter.
 */
public class CSGPredicatesTest extends UnitTest {

   static final int N0 = 100;  // number of mesh0 vertices
   static final int N1 = 100;  // number of mesh1 vertices

   Random myRand = new Random (1234);

   /**
    * Sign of (d-a) . ((b-a) x (c-a)), evaluated exactly with BigDecimal.
    */
   static int bigSign (Vector3d a, Vector3d b, Vector3d c, Vector3d d) {
      BigDecimal[][] r = new BigDecimal[3][3];
      Vector3d[] q = { b, c, d };
      for (int i=0; i<3; i++) {
         r[i][0] = new BigDecimal(q[i].x).subtract (new BigDecimal(a.x));
         r[i][1] = new BigDecimal(q[i].y).subtract (new BigDecimal(a.y));
         r[i][2] = new BigDecimal(q[i].z).subtract (new BigDecimal(a.z));
      }
      BigDecimal det =
         r[0][0].multiply (r[1][1].multiply(r[2][2]).subtract (
                              r[1][2].multiply(r[2][1])))
         .subtract (r[0][1].multiply (r[1][0].multiply(r[2][2]).subtract (
                                         r[1][2].multiply(r[2][0]))))
         .add (r[0][2].multiply (r[1][0].multiply(r[2][1]).subtract (
                                    r[1][1].multiply(r[2][0]))));
      return det.signum();
   }

   static int orient (CSGPredicates P, int[] ids, Vector3d[] p) {
      return P.orient3dExact (
         ids[0], p[0], ids[1], p[1], ids[2], p[2], ids[3], p[3]);
   }

   /**
    * Counts the transpositions of the points whose sign is not the
    * negative of {@code s}.
    */
   static int antisymmetryErrors (
      CSGPredicates P, int[] ids, Vector3d[] p, int s) {
      int nerrs = 0;
      for (int i=0; i<4; i++) {
         for (int j=i+1; j<4; j++) {
            int[] id2 = ids.clone();
            Vector3d[] p2 = p.clone();
            id2[i] = ids[j]; id2[j] = ids[i];
            p2[i] = p[j]; p2[j] = p[i];
            if (orient (P, id2, p2) != -s) {
               nerrs++;
            }
         }
      }
      return nerrs;
   }

   /**
    * Near-degenerate points (close to a common plane): exact signs must
    * agree with BigDecimal.
    */
   void testNearDegenerate() {
      CSGPredicates P = new CSGPredicates (N0, null);
      int nerrs = 0;
      for (int k=0; k<20000; k++) {
         Vector3d u = new Vector3d (
            myRand.nextDouble(), myRand.nextDouble(), myRand.nextDouble());
         Vector3d v = new Vector3d (
            myRand.nextDouble(), myRand.nextDouble(), myRand.nextDouble());
         Vector3d o = new Vector3d (
            myRand.nextDouble(), myRand.nextDouble(), myRand.nextDouble());
         Vector3d[] p = new Vector3d[4];
         for (int i=0; i<4; i++) {
            p[i] = new Vector3d (o);
            p[i].scaledAdd (myRand.nextDouble(), u);
            p[i].scaledAdd (myRand.nextDouble(), v);
         }
         int[] ids = new int[] {
            myRand.nextInt(50), 50+myRand.nextInt(50),
            100+myRand.nextInt(50), 150+myRand.nextInt(50) };
         int bs = bigSign (p[0], p[1], p[2], p[3]);
         if (bs != 0 && orient (P, ids, p) != bs) {
            nerrs++;
         }
      }
      checkEquals ("near-degenerate sign errors", nerrs, 0);
   }

   /**
    * Exactly degenerate points on a small integer grid (coplanar,
    * collinear, coincident), with and without eps directions: the fast
    * exact sign must equal the full perturbed expansion, agree with
    * BigDecimal where that is nonzero, and be antisymmetric.
    */
   void testGridDegenerate() {
      double[] dirs = new double[3*N0];
      for (int i=0; i<3*N0; i++) {
         dirs[i] = myRand.nextInt(3)-1; // many zero components
      }
      for (int pass=0; pass<2; pass++) {
         CSGPredicates P = new CSGPredicates (N0, pass==0 ? null : dirs);
         int nfull = 0, nbig = 0, nanti = 0;
         for (int k=0; k<10000; k++) {
            Vector3d[] p = new Vector3d[4];
            int[] ids = new int[4];
            HashSet<Integer> used = new HashSet<>();
            for (int i=0; i<4; i++) {
               int id;
               do {
                  id = myRand.nextInt (N0+N1+1);
               }
               while (!used.add(id));
               ids[i] = id;
               p[i] = new Vector3d (
                  myRand.nextInt(3), myRand.nextInt(3),
                  myRand.nextInt(4)==0 ? myRand.nextInt(2) : 0);
            }
            int s = orient (P, ids, p);
            int sf = P.orient3dPerturbed (
               ids[0], p[0], ids[1], p[1], ids[2], p[2], ids[3], p[3]);
            if (s != sf) {
               nfull++;
            }
            int bs = bigSign (p[0], p[1], p[2], p[3]);
            if (bs != 0 && s != bs) {
               nbig++;
            }
            nanti += antisymmetryErrors (P, ids, p, s);
         }
         String msg = "grid pass "+pass+": ";
         checkEquals (msg+"fast != full", nfull, 0);
         checkEquals (msg+"BigDecimal mismatches", nbig, 0);
         checkEquals (msg+"antisymmetry errors", nanti, 0);
         checkEquals (msg+"some SoS decisions", P.numSoS > 0, true);
      }
   }

   /**
    * A mesh0 vertex lying on the plane of three mesh1 points is moved off
    * it by its eps direction.
    */
   void testEpsResolution() {
      double[] dirs = new double[3*N0];
      dirs[2] = 1; // vertex 0 moves along +z
      Vector3d a = new Vector3d (0, 0, 0);
      Vector3d q0 = new Vector3d (-1, -1, 0);
      Vector3d q1 = new Vector3d (1, -1, 0);
      Vector3d q2 = new Vector3d (0, 1, 0);
      CSGPredicates P = new CSGPredicates (N0, dirs);
      checkEquals ("eps +z", P.orient3d (N0, q0, N0+1, q1, N0+2, q2, 0, a), 1);
      dirs[2] = -1;
      P = new CSGPredicates (N0, dirs);
      checkEquals ("eps -z", P.orient3d (N0, q0, N0+1, q1, N0+2, q2, 0, a), -1);
   }

   /**
    * Structured degenerate sets with various eps directions: the fast exact
    * paths (including the filtered first order eps term) must agree with
    * the full expansion, signs must be antisymmetric and agree with
    * BigDecimal where that is nonzero.
    */
   void testStructuredSets() {
      String[] setNames = {
         "coplanar2m0", "coincidentAcross", "zeroDirs", "inexactGrid",
         "unitDirs" };
      for (int set=0; set<setNames.length; set++) {
         double[] ds = new double[3*N0];
         for (int i=0; i<N0; i++) {
            Vector3d dv = new Vector3d (
               myRand.nextGaussian(), myRand.nextGaussian(),
               myRand.nextGaussian());
            dv.normalize();
            if (set == 2 && i%2 == 0) {
               dv.setZero();
            }
            if (set == 0 || set == 1) {
               dv.set (myRand.nextInt(3)-1, myRand.nextInt(3)-1,
                       myRand.nextInt(3)-1);
            }
            ds[3*i] = dv.x; ds[3*i+1] = dv.y; ds[3*i+2] = dv.z;
         }
         CSGPredicates P = new CSGPredicates (N0, ds);
         int nfull = 0, nanti = 0, nbig = 0;
         double off = (set == 3 ? 1e3 : 0);
         double h = (set == 3 ? 0.1 : 1);
         for (int k=0; k<5000; k++) {
            Vector3d[] p = new Vector3d[4];
            int[] ids = new int[4];
            HashSet<Integer> used = new HashSet<>();
            for (int i=0; i<4; i++) {
               int id;
               do {
                  // set 0: two points from mesh0, two from mesh1
                  if (set == 0) {
                     id = (i < 2 ? myRand.nextInt (N0) :
                           N0+myRand.nextInt (N1));
                  }
                  else {
                     id = myRand.nextInt (N0+N1);
                  }
               }
               while (!used.add(id));
               ids[i] = id;
               p[i] = new Vector3d (
                  off+h*myRand.nextInt(3), off+h*myRand.nextInt(3),
                  set == 0 ? off :
                  off+h*(myRand.nextInt(3)==0 ? myRand.nextInt(2) : 0));
            }
            if (set == 1) {
               // a mesh0 point coincident with a mesh1 point
               ids[0] = myRand.nextInt (N0);
               do {
                  ids[1] = N0+myRand.nextInt (N1);
               }
               while (ids[1]==ids[2] || ids[1]==ids[3]);
               while (ids[2] == ids[0] || ids[3] == ids[0]) {
                  ids[0] = myRand.nextInt (N0);
               }
               p[1] = new Vector3d (p[0]);
            }
            int s = orient (P, ids, p);
            int sf = P.orient3dPerturbed (
               ids[0], p[0], ids[1], p[1], ids[2], p[2], ids[3], p[3]);
            if (s != sf) {
               nfull++;
            }
            int bs = bigSign (p[0], p[1], p[2], p[3]);
            if (bs != 0 && s != bs) {
               nbig++;
            }
            nanti += antisymmetryErrors (P, ids, p, s);
         }
         String msg = "set "+setNames[set]+": ";
         checkEquals (msg+"fast != full", nfull, 0);
         checkEquals (msg+"BigDecimal mismatches", nbig, 0);
         checkEquals (msg+"antisymmetry errors", nanti, 0);
      }
   }

   /**
    * Segment-triangle tests on random generic data must agree with the
    * float filter of RobustPreds wherever that filter decides.
    */
   void testSegmentTriangle() {
      CSGPredicates P = new CSGPredicates (N0, null);
      int nerrs = 0;
      for (int k=0; k<20000; k++) {
         Point3d[] p = new Point3d[5];
         for (int i=0; i<5; i++) {
            p[i] = new Point3d (
               myRand.nextDouble(), myRand.nextDouble(), myRand.nextDouble());
         }
         int rf = RobustPreds.intersectSegmentTriangleFast (
            null, p[0], p[1], p[2], p[3], p[4], 2);
         if (rf == -1) {
            continue;
         }
         int re = P.intersectSegmentTriangle (
            0, p[0], 1, p[1], 2, p[2], 3, p[3], 4, p[4], null, null);
         int fs = (rf == 0 ? 0 :
                   ((rf & RobustPreds.TAIL_OUTSIDE) != 0 ? 1 : -1));
         if (fs != re) {
            nerrs++;
         }
      }
      checkEquals ("segment-triangle mismatches", nerrs, 0);
   }

   public void test() {
      testNearDegenerate();
      testGridDegenerate();
      testEpsResolution();
      testStructuredSets();
      testSegmentTriangle();
   }

   public static void main (String[] args) {
      CSGPredicatesTest tester = new CSGPredicatesTest();
      tester.runtest();
   }
}
