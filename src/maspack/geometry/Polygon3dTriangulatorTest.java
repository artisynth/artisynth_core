/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.*;

import maspack.matrix.*;
import maspack.util.*;

/**
 * Tests Polygon3dTriangulator. Each triangulation is checked for the
 * expected number of triangles, consistent orientation, total area equal to
 * the polygon area, and topology: every loop edge is used once in its own
 * direction, and every other edge once in each direction.
 */
public class Polygon3dTriangulatorTest extends UnitTest {

   private static final double EPS = 1e-10;

   // 2D polygons, as (x,y) pairs

   static double[] triangle = new double[] {
      0.0, 0.0,
      1.0, 0.0,
      1.0, 1.0,
   };

   static double[] square = new double[] {
      +1.0, 1.0,
      -1.0, 1.0,
      -1.0, -1.0,
      +1.0, -1.0
   };

   static double[] fiveSided = new double[] {
      0.0, 0.0,
      1.0, 0.0,
      2.0, 1.0,
      0.5, 2.0,
      0.0, 1.0,
   };

   static double[] angle = new double[] {
      0.0, 0.0,
      1.0, 0.0,
      2.0, 0.0,
      2.0, 1.0,
      1.0, 1.0,
      1.0, 2.0,
      0.0, 2.0,
      0.0, 1.0 };

   static double[] man = new double[] {
      0.0, -1.0,
      0.5, -5.0,
      0.5, -9.0,
      1.5, -9.0,
      1.5, -5.0,
      1.5, -1.0,
      1.5,  0.0,
      1.0,  1.5,
      1.5,  3.5,
      3.5,  0.0,
      4.5,  0.5,
      2.0,  5.0,
      0.5,  5.5,
      0.5,  6.0,
      1.2,  7.0,
      1.0,  8.0,
      0.5,  9.0,

     -0.5,  9.0,
     -1.0,  8.0,
     -1.2,  7.0,
     -0.5,  6.0,
     -0.5,  5.5,
     -2.0,  5.0,
     -4.5,  0.5,
     -3.5,  0.0,
     -1.5,  3.5,
     -1.0,  1.5,
     -1.5,  0.0,
     -1.5, -1.0,
     -1.5, -5.0,
     -1.5, -9.0,
     -0.5, -9.0,
     -0.5, -5.0 };

   static double[] connectedHole = new double[] {
      0.0, -2.0,
      2.0, -2.0,
      2.0,  0.0,
      1.0,  0.0,
      0.0, -1.0,
     -1.0, -1.0,
     -1.0,  1.0,
      0.0,  1.0,
      1.0,  0.0,
      2.0,  0.0,
      2.0,  2.0,
      0.0,  2.0,
     -2.0,  2.0,
     -2.0, -2.0
   };

   static double[] innerSquare = new double[] {
      0.0,  1.0, 
      0.0,  3.0,
      2.0,  3.0,
      2.0,  1.0,
   };

   static double[] innerTriangle = new double[] {
     -2.0,  2.0, 
     -2.0,  4.0,
      0.0,  4.0,
   };

   static double[] outerPoly = new double[] {
     -4.0, 1.0,
      0.0, 0.0,
      3.0, 0.0,
      3.0, 4.0,
     -2.0, 5.0,
   };

   static double[] outerPoly2 = new double[] {
      0.0, 0.0,
      1.0, 4.0,
     -2.0, 7.0,
     -3.0, 7.0,
     -4.0, 4.0,
     -3.0, 4.0,
     -2.0, 6.0,
     -3.0, 0.0,
   };

   // 3D polygons, as (x,y,z) triples

   static double[] longPoly = new double[] {
      4.617858690349127, 4.617858690349127, 5.0,
      4.638185701989151, 4.9022519930221975, 5.0,
      4.673832265199071, 5.400979696815883, 5.0,
      4.70947882840899, 5.899707400609566, 5.0,
      4.7451253916189104, 6.3984351044032515, 5.0,
      4.780771954828831, 6.897162808196936, 5.0,
      4.816418518038751, 7.39589051199062, 5.0,
      4.852065081248671, 7.8946182157843054, 5.0,
      4.887711644458592, 8.393345919577989, 5.0,
      4.923358207668512, 8.892073623371674, 5.0,
      4.959004770878432, 9.39080132716536, 5.0,
      4.994651334088353, 9.889529030959043, 5.0,
      5.030297897298272, 10.388256734752728, 5.0,
      5.065944460508192, 10.886984438546413, 5.0,
      5.101591023718112, 11.385712142340097, 5.0,
      5.137237586928032, 11.88443984613378, 5.0,
      5.1728841501379526, 12.383167549927467, 5.0,
      5.208530713347873, 12.88189525372115, 5.0,
      5.244177276557793, 13.380622957514836, 5.0,
      5.2798238397677135, 13.879350661308521, 5.0,
      5.778551543561397, 13.8437040980986, 5.0,
      6.277279247355082, 13.808057534888679, 5.0,
      6.776006951148766, 13.77241097167876, 5.0,
      7.274734654942451, 13.73676440846884, 5.0,
      7.7734623587361344, 13.70111784525892, 5.0,
      8.27219006252982, 13.665471282049, 5.0,
      8.770917766323503, 13.629824718839078, 5.0,
      9.269645470117188, 13.594178155629159, 5.0,
      9.768373173910874, 13.55853159241924, 5.0,
      10.267100877704559, 13.52288502920932, 5.0,
      10.765828581498242, 13.487238465999399, 5.0,
      11.264556285291928, 13.451591902789477, 5.0,
      11.763283989085611, 13.415945339579558, 5.0,
      12.262011692879296, 13.380298776369639, 5.0,
      12.76073939667298, 13.34465221315972, 5.0,
      13.259467100466665, 13.309005649949798, 5.0,
      13.255653775153409, 13.255653775153409, 5.0,
      14.241374874535156, 14.241374874535156, 5.0,
      13.829487930680191, 14.270814494327247, 5.0,
      13.330760226886506, 14.306461057537167, 5.0,
      12.83203252309282, 14.342107620747088, 5.0,
      12.333304819299137, 14.377754183957009, 5.0,
      11.834577115505452, 14.413400747166929, 5.0,
      11.335849411711767, 14.449047310376848, 5.0,
      10.837121707918083, 14.484693873586767, 5.0,
      10.3383940041244, 14.520340436796689, 5.0,
      9.839666300330714, 14.55598700000661, 5.0,
      9.340938596537029, 14.59163356321653, 5.0,
      8.842210892743342, 14.627280126426449, 5.0,
      8.343483188949659, 14.662926689636368, 5.0,
      7.844755485155974, 14.69857325284629, 5.0,
      7.346027781362291, 14.73421981605621, 5.0,
      6.847300077568606, 14.76986637926613, 5.0,
      6.348572373774923, 14.80551294247605, 5.0,
      5.849844669981238, 14.841159505685969, 5.0,
      5.351116966187554, 14.87680606889589, 5.0,
      4.852389262393869, 14.912452632105811, 5.0,
      4.353661558600184, 14.94809919531573, 5.0,
      4.318014995390263, 14.449371491522045, 5.0,
      4.282368432180343, 13.95064378772836, 5.0,
      4.246721868970422, 13.451916083934673, 5.0,
      4.211075305760502, 12.95318838014099, 5.0,
      4.175428742550581, 12.454460676347306, 5.0,
      4.139782179340662, 11.955732972553623, 5.0,
      4.1041356161307405, 11.457005268759938, 5.0,
      4.068489052920821, 10.958277564966252, 5.0,
      4.032842489710902, 10.459549861172569, 5.0,
      3.997195926500982, 9.960822157378884, 5.0,
      3.961549363291062, 9.462094453585198, 5.0,
      3.9259028000811416, 8.963366749791515, 5.0,
      3.8902562368712212, 8.46463904599783, 5.0,
      3.854609673661301, 7.965911342204145, 5.0,
      3.8189631104513806, 7.467183638410461, 5.0,
      3.7833165472414603, 6.9684559346167765, 5.0,
      3.74766998403154, 6.469728230823092, 5.0,
      3.7120234208216196, 5.971000527029407, 5.0,
      3.6763768576117, 5.4722728232357225, 5.0,
      3.6407302944017808, 4.973545119442038, 5.0,
      3.6050837311918604, 4.474817415648353, 5.0,
      3.56943716798194, 3.9760897118546685, 5.0,
      3.5381343047485956, 3.5381343047485956, 5.0,
   };

   static double[] holeTriangle = new double[] {
      5.0, -5.0, 0.0,
      5.0, 5.0, 0.0,
      -5.0, 5.0, 0.0,
   };

   static double[] hole0 = new double[] {
      3.0, -1.4766200423477458, 2.1684043449710089E-19,
      2.6117656100123083, -1.0, 2.1684043449710089E-19,
      3.0, -0.843574415217252, 2.1684043449710089E-19,
      3.2766730928634455, -1.0, -8.673617379884035E-19,
   };

   static double[] hole1 = new double[] {
      3.0, 2.6635016477605364, -1.3010426069826053E-18,
      2.584941216554936, 3.0, 0.0,
      3.0000000000000004, 3.5536038529683243, -4.3368086899420177E-19,
      3.5536038529683243, 3.0, 8.673617379884035E-19,
   };

   static double[] collinearSliverPoly = new double[] {
      -0.7533995525198021, 0.04751201507348588, 0.6700786310124154,
      -0.7089470464973641, -0.0185356061867301, 0.739105563769411,
      -0.7363036101863488, 0.007134161098182936, 0.705740270162975,
      -0.7531916368619538, 0.046500466479115016, 0.6708290989999816,
      -0.7532162287825223, 0.04655779070494677, 0.6707782622287775,
      -0.7532181282091547, 0.046562218303877974, 0.6707743357067777,
      -0.7532435915223366, 0.04662157376215523, 0.670721697580255,
      -0.7532448343250012, 0.04662447075836218, 0.670719128440747,
      -0.7532883618643081, 0.0467259342648896, 0.6706291476866758,
      -0.7532884726682808, 0.04672619255101799, 0.6706289186311128,
      -0.7532884760766253, 0.046726200495932624, 0.6706289115853342,
      -0.7532885323761743, 0.046726331731232335, 0.6706287952020981,
      -0.7532886983170777, 0.04672671854257495, 0.670628452166681,
      -0.7532888062619664, 0.04672697016412538, 0.6706282290214575,
      -0.7532888533069568, 0.04672707982687622, 0.6706281317693777,
      -0.7532891234760056, 0.04672770959597156, 0.6706275732720419,
      -0.7532891274766977, 0.04672771892165922, 0.670627565001754,
      -0.753289141102078, 0.04672775068267509, 0.6706275368351721,
      -0.7532892754376291, 0.046728063821351744, 0.6706272591347928,
      -0.7532892906626604, 0.04672809931118382, 0.6706272276613896,
      -0.7532892952983093, 0.04672811011696829, 0.6706272180785092,
      -0.7532893276653462, 0.04672818556513505, 0.6706271511689064,
      -0.7532897208084867, 0.04672910198913325, 0.6706263384577629,
      -0.7532897321819161, 0.046729128500809486, 0.6706263149464463,
      -0.7532899061427863, 0.04672953400684493, 0.6706259553320382,
      -0.7532899087998849, 0.046729540200591335, 0.6706259498392458,
      -0.7532899416203601, 0.04672961670573156, 0.6706258819922885,
      -0.7532904498869586, 0.04673080148465894, 0.6706248312962801,
      -0.7532904521268153, 0.046730806705807135, 0.6706248266660159,
      -0.7532904708352636, 0.04673085031554908, 0.6706247879916432,
      -0.7532904742362041, 0.04673085824320473, 0.6706247809611703,
      -0.7532904986935727, 0.04673091525378747, 0.6706247304025468,
      -0.7532905030169519, 0.04673092533166517, 0.6706247214651951,
      -0.7532908779071662, 0.04673179920775156, 0.6706239464867628,
      -0.7532958013098197, 0.0467671461647862, 0.6705992414743572,
      -0.7532974380903775, 0.04677889722723768, 0.6705910283163374,
      -0.7532974779107653, 0.046779183112759325, 0.6705908285026632
   };

   /**
    * Polygon given by an outer loop and holes, with vertices identified by
    * index into a position array.
    */
   static class Poly {
      ArrayList<Point3d> pos = new ArrayList<>();
      int[] outer;
      ArrayList<int[]> holes = new ArrayList<>();
      Vector3d nrm = new Vector3d (0, 0, 1);

      int[] addLoop (double[] vals, int dim) {
         int n = vals.length/dim;
         int[] loop = new int[n];
         for (int i=0; i<n; i++) {
            double z = (dim == 3 ? vals[dim*i+2] : 0);
            loop[i] = pos.size();
            pos.add (new Point3d (vals[dim*i], vals[dim*i+1], z));
         }
         return loop;
      }

      Poly (int dim, double[] outerVals, double[]... holeVals) {
         outer = addLoop (outerVals, dim);
         for (double[] hv : holeVals) {
            holes.add (addLoop (hv, dim));
         }
      }

      Poly (Poly old) {
         for (Point3d p : old.pos) {
            pos.add (new Point3d (p));
         }
         outer = old.outer.clone();
         for (int[] hole : old.holes) {
            holes.add (hole.clone());
         }
         nrm.set (old.nrm);
      }

      Point3d[] posArray() {
         return pos.toArray (new Point3d[0]);
      }

      void transform (RigidTransform3d T) {
         for (Point3d p : pos) {
            p.transform (T);
         }
         nrm.transform (T);
      }

      int numLoopVertices() {
         int n = outer.length;
         for (int[] hole : holes) {
            n += hole.length;
         }
         return n;
      }

      int numSharedHoleVertices() {
         HashSet<Integer> outerIdxs = new HashSet<>();
         for (int i : outer) {
            outerIdxs.add (i);
         }
         int num = 0;
         for (int[] hole : holes) {
            for (int i : hole) {
               if (outerIdxs.contains (i)) {
                  num++;
               }
            }
         }
         return num;
      }

      ArrayList<Vertex3d> vertices() {
         ArrayList<Vertex3d> vtxs = new ArrayList<>();
         for (int i=0; i<pos.size(); i++) {
            Vertex3d vtx = new Vertex3d (pos.get(i));
            vtx.setIndex (i);
            vtxs.add (vtx);
         }
         return vtxs;
      }
   }

   static void reverse (int[] loop) {
      int n = loop.length;
      for (int i=0; i<n/2; i++) {
         int tmp = loop[i]; loop[i] = loop[n-1-i]; loop[n-1-i] = tmp;
      }
   }

   /**
    * Returns the signed area of a loop about the unit vector nrm.
    */
   static double loopArea (Point3d[] pos, int[] loop, Vector3d nrm) {
      Vector3d sum = new Vector3d();
      Vector3d xprod = new Vector3d();
      for (int k=0; k<loop.length; k++) {
         xprod.cross (pos[loop[k]], pos[loop[(k+1)%loop.length]]);
         sum.add (xprod);
      }
      return sum.dot (nrm)/2;
   }

   static double triArea (Point3d[] pos, int[] tri, Vector3d nrm) {
      Vector3d u = new Vector3d();
      Vector3d v = new Vector3d();
      Vector3d xprod = new Vector3d();
      u.sub (pos[tri[1]], pos[tri[0]]);
      v.sub (pos[tri[2]], pos[tri[0]]);
      xprod.cross (u, v);
      return xprod.dot (nrm)/2;
   }

   static long dart (int a, int b) {
      return (((long)a) << 32) | (b & 0xffffffffL);
   }

   /**
    * Checks a triangulation of a polygon, whose outer loop is CCW and holes
    * CW about the polygon normal.
    */
   void checkTriangulation (
      String name, Poly poly, ArrayList<int[]> tris, boolean valid) {

      Point3d[] pos = poly.posArray();
      Vector3d nrm = new Vector3d (poly.nrm);
      nrm.normalize();
      if (!valid) {
         throw new TestException (name+": triangulation not valid");
      }
      // a hole sharing a vertex with another loop is bridged there with no
      // extra vertices
      int nexpected =
         poly.numLoopVertices() - 2 + 2*poly.holes.size() -
         2*poly.numSharedHoleVertices();
      if (tris.size() != nexpected) {
         throw new TestException (
            name+": "+tris.size()+" triangles, expected "+nexpected);
      }
      // areas
      double parea = loopArea (pos, poly.outer, nrm);
      for (int[] hole : poly.holes) {
         parea += loopArea (pos, hole, nrm);
      }
      double tarea = 0;
      double atol = EPS*Math.abs(parea);
      for (int[] tri : tris) {
         double a = triArea (pos, tri, nrm);
         if (a < -atol) {
            throw new TestException (
               name+": triangle "+Arrays.toString(tri)+
               " is inverted, area="+a);
         }
         tarea += a;
      }
      if (Math.abs (tarea-parea) > atol) {
         throw new TestException (
            name+": triangle area "+tarea+" != polygon area "+parea);
      }
      // topology
      HashMap<Long,Integer> counts = new HashMap<>();
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            counts.merge (dart (tri[k], tri[(k+1)%3]), 1, Integer::sum);
         }
      }
      ArrayList<int[]> loops = new ArrayList<>();
      loops.add (poly.outer);
      loops.addAll (poly.holes);
      for (int[] loop : loops) {
         for (int k=0; k<loop.length; k++) {
            long d = dart (loop[k], loop[(k+1)%loop.length]);
            Integer cnt = counts.get (d);
            if (cnt == null || cnt == 0) {
               throw new TestException (
                  name+": loop edge "+loop[k]+"->"+
                  loop[(k+1)%loop.length]+" not used");
            }
            counts.put (d, cnt-1);
         }
      }
      for (Map.Entry<Long,Integer> e : counts.entrySet()) {
         long d = e.getKey();
         int a = (int)(d >>> 32);
         int b = (int)d;
         Integer rcnt = counts.get (dart (b, a));
         if (!e.getValue().equals (rcnt == null ? 0 : rcnt)) {
            throw new TestException (
               name+": edge "+a+"->"+b+" used "+e.getValue()+
               " times, but "+b+"->"+a+" used "+rcnt+" times");
         }
      }
   }

   /**
    * Triangulates a polygon using the index-based method.
    */
   void testIndexed (String name, Poly poly, boolean useNormal) {
      Polygon3dTriangulator triangulator = new Polygon3dTriangulator();
      ArrayList<int[]> tris = new ArrayList<>();
      boolean valid = triangulator.triangulate (
         tris, poly.posArray(), poly.outer, poly.holes,
         useNormal ? poly.nrm : null);
      checkTriangulation (name, poly, tris, valid);
   }

   /**
    * Triangulates a polygon using the vertex-based method. If {@code
    * misorient} is true, the loops are given with the wrong orientation.
    */
   void testVertices (
      String name, Poly poly, boolean useNormal, boolean misorient) {
      ArrayList<Vertex3d> vtxs = poly.vertices();
      ArrayList<Vertex3d> outer = new ArrayList<>();
      for (int i : poly.outer) {
         outer.add (vtxs.get(i));
      }
      ArrayList<ArrayList<Vertex3d>> holes = new ArrayList<>();
      for (int[] hole : poly.holes) {
         ArrayList<Vertex3d> hvtxs = new ArrayList<>();
         for (int i : hole) {
            hvtxs.add (vtxs.get(i));
         }
         holes.add (hvtxs);
      }
      if (misorient) {
         Collections.reverse (outer);
         for (ArrayList<Vertex3d> hole : holes) {
            Collections.reverse (hole);
         }
      }
      Polygon3dTriangulator triangulator = new Polygon3dTriangulator();
      ArrayList<Vertex3d[]> vtris = new ArrayList<>();
      boolean valid = triangulator.triangulate (
         vtris, outer, holes, useNormal ? poly.nrm : null);
      ArrayList<int[]> tris = new ArrayList<>();
      for (Vertex3d[] vt : vtris) {
         tris.add (new int[] {
               vt[0].getIndex(), vt[1].getIndex(), vt[2].getIndex() });
      }
      checkTriangulation (name, poly, tris, valid);
   }

   /**
    * Tests a polygon in its own frame and in random poses, using all
    * triangulate variants.
    */
   void testPoly (String name, Poly poly) {
      testIndexed (name, poly, true);
      testIndexed (name+" (no normal)", poly, false);
      testVertices (name+" (vertices)", poly, true, false);
      testVertices (name+" (vertices, misoriented)", poly, true, true);
      testVertices (name+" (vertices, no normal)", poly, false, false);
      for (int i=0; i<5; i++) {
         Poly tpoly = new Poly (poly);
         RigidTransform3d T = new RigidTransform3d();
         T.setRandom();
         T.p.scale (1000);
         tpoly.transform (T);
         String tname = name+" (pose "+i+")";
         testIndexed (tname, tpoly, true);
         testIndexed (tname+" (no normal)", tpoly, false);
         testVertices (tname+" (vertices)", tpoly, true, false);
      }
   }

   public void testPolygons() {
      testPoly ("triangle", new Poly (2, triangle));
      testPoly ("square", new Poly (2, square));
      testPoly ("fiveSided", new Poly (2, fiveSided));
      testPoly ("angle", new Poly (2, angle));
      testPoly ("man", new Poly (2, man));
      testPoly ("connectedHole", new Poly (2, connectedHole));
      testPoly ("outerPoly2+innerTriangle",
                new Poly (2, outerPoly2, innerTriangle));
      testPoly ("outerPoly+innerSquare+innerTriangle",
                new Poly (2, outerPoly, innerSquare, innerTriangle));
      testPoly ("longPoly", new Poly (3, longPoly));
      testPoly ("holeTriangle+hole0+hole1",
                new Poly (3, holeTriangle, hole0, hole1));
      Poly sliver = new Poly (3, collinearSliverPoly);
      sliver.nrm.set (
         0.48463151893730155, -0.4547493044626648, -0.7472184158218041);
      if (loopArea (sliver.posArray(), sliver.outer, sliver.nrm) < 0) {
         reverse (sliver.outer);
      }
      testIndexed ("collinearSliver", sliver, true);
      testVertices ("collinearSliver (vertices)", sliver, true, false);
   }

   /**
    * Tests holes that touch the outer loop at a vertex, both with a
    * coincident vertex and with a shared one.
    */
   public void testTouchingHoles() {
      // clockwise, touching the outer square at (1,1)
      double[] hole = new double[] {
         1.0, 1.0,
         0.0, -0.5,
         0.0, 0.5,
      };
      // coincident vertex
      testPoly ("touching hole", new Poly (2, square, hole));
      // shared vertex
      Poly poly = new Poly (2, square, hole);
      poly.holes.get(0)[0] = poly.outer[0];
      testIndexed ("shared hole vertex", poly, true);
      testVertices ("shared hole vertex (vertices)", poly, true, false);
   }

   /**
    * Tests that a diagonal duplicating an edge in the shared edge set is
    * avoided.
    */
   public void testEdgeSet() {
      Point3d[] pos = new Point3d[] {
         new Point3d (0, 0, 0),
         new Point3d (1, 0, 0),
         new Point3d (1, 1, 0),
         new Point3d (0, 1, 0),
      };
      int[] quad = new int[] { 0, 1, 2, 3 };
      Polygon3dTriangulator triangulator = new Polygon3dTriangulator();
      ArrayList<int[]> tris = new ArrayList<>();
      triangulator.triangulate (tris, pos, quad, null, Vector3d.Z_UNIT);
      int[] diag = findDiagonal (tris);
      // add that diagonal as an edge of some other polygon
      LongHashSet edges = new LongHashSet();
      triangulator.setEdgeSet (edges);
      triangulator.addLoopEdges (new int[] { diag[0], diag[1], 7 });
      tris.clear();
      boolean valid = triangulator.triangulate (
         tris, pos, quad, null, Vector3d.Z_UNIT);
      int[] diag1 = findDiagonal (tris);
      if (!valid ||
          Polygon3dTriangulator.edgeKey (diag[0], diag[1]) ==
          Polygon3dTriangulator.edgeKey (diag1[0], diag1[1])) {
         throw new TestException (
            "edge set: diagonal "+diag1[0]+"-"+diag1[1]+" duplicates edge");
      }
      if (!edges.contains (
             Polygon3dTriangulator.edgeKey (diag1[0], diag1[1]))) {
         throw new TestException ("edge set: diagonal not added");
      }
      if (!edges.contains (Polygon3dTriangulator.edgeKey (3, 0))) {
         throw new TestException ("edge set: loop edge not added");
      }
   }

   /**
    * Returns the diagonal of a triangulated quad.
    */
   private int[] findDiagonal (ArrayList<int[]> tris) {
      if (tris.size() != 2) {
         throw new TestException (
            "quad triangulated into "+tris.size()+" triangles");
      }
      int[] diag = new int[2];
      int k = 0;
      for (int v : tris.get(0)) {
         for (int w : tris.get(1)) {
            if (v == w) {
               diag[k++] = v;
            }
         }
      }
      return diag;
   }

   /**
    * Tests triangulation of a non-convex mesh face.
    */
   public void testFace() {
      PolygonalMesh mesh = new PolygonalMesh();
      int n = man.length/2;
      int[] idxs = new int[n];
      for (int i=0; i<n; i++) {
         mesh.addVertex (man[2*i], man[2*i+1], 0);
         idxs[i] = i;
      }
      Face face = mesh.addFace (idxs);
      RigidTransform3d T = new RigidTransform3d();
      T.setRandom();
      mesh.transform (T);
      Polygon3dTriangulator triangulator = new Polygon3dTriangulator();
      ArrayList<Vertex3d[]> vtris = new ArrayList<>();
      boolean valid = triangulator.triangulate (vtris, face);
      Poly poly = new Poly (2, man);
      poly.transform (T);
      ArrayList<int[]> tris = new ArrayList<>();
      for (Vertex3d[] vt : vtris) {
         tris.add (new int[] {
               vt[0].getIndex(), vt[1].getIndex(), vt[2].getIndex() });
      }
      checkTriangulation ("face", poly, tris, valid);
   }

   /**
    * Returns the vertices of a random polygon that is star-shaped about
    * (cx,cy), counterclockwise, with radii in [rmin, rmax].
    */
   private double[] randomStar (
      int n, double cx, double cy, double rmin, double rmax) {
      Random rand = RandomGenerator.get();
      double[] angs = new double[n];
      double maxGap;
      do {
         // angular gaps must be less than pi for the polygon to contain
         // (cx,cy)
         for (int i=0; i<n; i++) {
            angs[i] = 2*Math.PI*rand.nextDouble();
         }
         Arrays.sort (angs);
         maxGap = angs[0] + 2*Math.PI - angs[n-1];
         for (int i=1; i<n; i++) {
            maxGap = Math.max (maxGap, angs[i]-angs[i-1]);
         }
      }
      while (maxGap > 0.9*Math.PI);
      double[] vals = new double[2*n];
      for (int i=0; i<n; i++) {
         double r = rmin + (rmax-rmin)*rand.nextDouble();
         vals[2*i] = cx + r*Math.cos (angs[i]);
         vals[2*i+1] = cy + r*Math.sin (angs[i]);
      }
      return vals;
   }

   private double[] reversed (double[] vals) {
      int n = vals.length/2;
      double[] rev = new double[2*n];
      for (int i=0; i<n; i++) {
         rev[2*i] = vals[2*(n-1-i)];
         rev[2*i+1] = vals[2*(n-1-i)+1];
      }
      return rev;
   }

   /**
    * Returns the distance from the origin to the segment (a,b).
    */
   private double segmentDistance (
      double ax, double ay, double bx, double by) {
      double ux = bx-ax, uy = by-ay;
      double l2 = ux*ux + uy*uy;
      double t = l2 > 0 ? -(ax*ux + ay*uy)/l2 : 0;
      t = Math.max (0, Math.min (1, t));
      return Math.hypot (ax + t*ux, ay + t*uy);
   }

   /**
    * Tests random star-shaped polygons with up to two holes.
    */
   public void testRandom() {
      Random rand = RandomGenerator.get();
      for (int k=0; k<200; k++) {
         int n = 3 + rand.nextInt (40);
         double[] outer = randomStar (n, 0, 0, 1.0, 3.0);
         // radius of the disk about the origin contained in the outer
         // polygon
         double rin = Double.POSITIVE_INFINITY;
         for (int i=0; i<n; i++) {
            int j = (i+1)%n;
            rin = Math.min (
               rin, segmentDistance (
                  outer[2*i], outer[2*i+1], outer[2*j], outer[2*j+1]));
         }
         int nholes = rand.nextInt (3);
         double[][] holes = new double[nholes][];
         for (int h=0; h<nholes; h++) {
            // holes lie in disjoint disks of radius 0.4*rin, inside that
            // disk
            double cx = (nholes == 1 ? 0 : (h == 0 ? -0.5 : 0.5))*rin;
            int m = 3 + rand.nextInt (10);
            holes[h] =
               reversed (randomStar (m, cx, 0, 0.1*rin, 0.4*rin));
         }
         Poly poly = new Poly (2, outer, holes);
         RigidTransform3d T = new RigidTransform3d();
         T.setRandom();
         poly.transform (T);
         testIndexed ("random "+k, poly, true);
      }
   }

   public void test() {
      testPolygons();
      testTouchingHoles();
      testEdgeSet();
      testFace();
      testRandom();
   }

   public static void main (String[] args) {
      RandomGenerator.setSeed (0x1234);
      Polygon3dTriangulatorTest tester = new Polygon3dTriangulatorTest();
      tester.runtest();
   }
}
