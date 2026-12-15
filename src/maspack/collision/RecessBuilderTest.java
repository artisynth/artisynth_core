/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import argparser.ArgParser;
import argparser.BooleanHolder;
import argparser.DoubleHolder;
import argparser.StringHolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;

import maspack.matrix.Point3d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.Vector3d;
import maspack.matrix.Vector3i;
import maspack.util.PathFinder;
import maspack.util.RandomGenerator;
import maspack.util.TestException;
import maspack.util.UnitTest;
import maspack.geometry.*;

/**
 * Tests RecessBuilder.
 */
public class RecessBuilderTest extends UnitTest {

   // clearance between B and the recess
   double myClearance = 0.02;
   SurfaceMeshIntersector myIntersector = new SurfaceMeshIntersector();
   // if non-null, the recessed mesh for each test is written here
   File myOutputDir = null;
   // if non-null, mesh B for each test is written here
   File myInputDir = null;
   // method used to build the swept volume
   RecessBuilder.Method myMethod = RecessBuilder.Method.SWEEP;
   // if true, intersections along the path and non-manifold results are
   // reported instead of causing failure
   boolean myLenient = false;
   // if true, the builder prints diagnostic information
   boolean myVerbose = false;
   // if >= 0, the reconditioning tolerance for the builder's intersector
   double myReconTol = -1;
   // if true, degenerate features of the result cause failure
   boolean myCheckDegenerate = false;

   /**
    * Writes a mesh to dir/fileName, if dir is not null.
    */
   void writeMesh (PolygonalMesh mesh, File dir, String fileName) {
      if (dir != null) {
         try {
            mesh.write (new File (dir, fileName), "%.10g", false);
         }
         catch (IOException e) {
            throw new TestException ("can't write " + fileName + ": " + e);
         }
      }
   }

   /**
   * Counts degenerate features of a mesh: vertices closer than 1e-8 to an
   * earlier vertex, faces with area < 1e-12, and thin faces whose area is
   * less than 1e-4 times their longest edge length squared.
   */
   int[] countDegeneracies (PolygonalMesh mesh) {
      double tol = 1e-8;
      HashMap<Vector3i,ArrayList<Point3d>> cells = new HashMap<>();
      int ndup = 0;
      for (Vertex3d v : mesh.getVertices()) {
         Point3d p = v.getPosition();
         int ix = (int)Math.floor(p.x/tol);
         int iy = (int)Math.floor(p.y/tol);
         int iz = (int)Math.floor(p.z/tol);
         boolean dup = false;
         for (int i=-1; i<=1 && !dup; i++) {
            for (int j=-1; j<=1 && !dup; j++) {
               for (int k=-1; k<=1 && !dup; k++) {
                  ArrayList<Point3d> list =
                     cells.get (new Vector3i (ix+i, iy+j, iz+k));
                  if (list != null) {
                     for (Point3d q : list) {
                        if (q.distance (p) <= tol) {
                           dup = true;
                           break;
                        }
                     }
                  }
               }
            }
         }
         if (dup) {
            ndup++;
         }
         Vector3i key = new Vector3i (ix, iy, iz);
         ArrayList<Point3d> list = cells.get (key);
         if (list == null) {
            list = new ArrayList<>();
            cells.put (key, list);
         }
         list.add (p);
      }
      int nzero = 0;
      int nthin = 0;
      for (Face f : mesh.getFaces()) {
         double area = f.computeArea();
         double maxLenSqr = 0;
         HalfEdge he0 = f.firstHalfEdge();
         HalfEdge he = he0;
         do {
            maxLenSqr = Math.max (maxLenSqr, he.lengthSquared());
            he = he.getNext();
         }
         while (he != he0);
         if (area < 1e-12) {
            nzero++;
         }
         else if (area < 1e-4*maxLenSqr) {
            nthin++;
         }
      }
      return new int[] { ndup, nzero, nthin };
   }

   /**
    * Creates the block A used for all tests: a 4 x 4 x 2 box centered at
    * the origin, with each side divided into 10 x 10 quads and then
    * triangulated.
    */
   public static PolygonalMesh createBlock() {
      // each side is divided into 10 x 10 quads, then triangulated
      PolygonalMesh mesh = MeshFactory.createBox (
         4, 4, 2, Point3d.ZERO, 10, 10, 10,
         /*addNormals=*/false, MeshFactory.FaceType.QUAD);
      mesh.triangulate();
      return mesh;
   }

   /**
    * Creates a recess for B in a block, and checks that the result is closed
    * and manifold, and that B does not intersect it at any point along its
    * insertion path. Returns the volume removed from the block.
    */
   double testRecess (
      String name, PolygonalMesh meshB, Vector3d u, RecessBuilder builder) {

      writeMesh (meshB, myInputDir, name + ".obj");
      PolygonalMesh meshA = createBlock();
      builder.setMethod (myMethod);
      builder.setClearance (myClearance);
      builder.setVerbose (myVerbose);
      if (myReconTol >= 0) {
         builder.getIntersector().setReconditionTol (myReconTol);
      }
      long t0 = System.nanoTime();
      PolygonalMesh result = builder.createRecess (meshA, meshB, u);
      double secs = (System.nanoTime()-t0)*1e-9;
      if (myMethod == RecessBuilder.Method.UNION) {
         System.out.printf (
            "%s: splits %d, redundant %d, culled %d, "+
            "notch fills %d, pruned %d, faces %d, time %.2fs%n", name,
            builder.numSplits(),
            builder.numRedundantSolids(), builder.numCulledSolids(),
            builder.numNotchFills(), builder.numPrunedFaces(),
            result.numFaces(), secs);
      }
      else {
         System.out.printf (
            "%s: envelope errors %d, notch fills %d, pruned %d, faces %d, "+
            "time %.2fs%n",
            name, builder.numEnvelopeErrors(), builder.numNotchFills(),
            builder.numPrunedFaces(), result.numFaces(), secs);
      }
      if (!result.isClosed() || !result.isManifold()) {
         String msg = name + ": result is not closed and manifold";
         if (myLenient) {
            System.out.println ("  " + msg);
         }
         else {
            throw new TestException (msg);
         }
      }
      int nselfix = RecessBuilder.findSelfIntersections (result).size();
      if (nselfix > 0) {
         String msg = name + ": result has " + nselfix +
            " self-intersecting face pairs";
         if (myLenient) {
            System.out.println ("  " + msg);
         }
         else {
            throw new TestException (msg);
         }
      }
      int[] degen = countDegeneracies (result);
      System.out.printf (
         "%s: dup verts %d, zero-area faces %d, thin faces %d%n",
         name, degen[0], degen[1], degen[2]);
      if (myCheckDegenerate && (degen[0] > 0 || degen[1] > 0)) {
         throw new TestException (
            name + ": result has duplicate vertices or zero-area faces");
      }
      double removed = meshA.computeVolume() - result.computeVolume();
      if (myVerbose) {
         System.out.printf (
            "%s: removed volume %.6f, time %.2fs%n", name, removed, secs);
      }
      if (removed <= 0) {
         throw new TestException (name + ": no volume removed");
      }
      // check that B does not intersect the result along its path
      Vector3d dir = new Vector3d (u);
      dir.normalize();
      int nsteps = 10;
      double pathLen = 4.0;
      double t = 0;
      for (int i=0; i<=nsteps; i++) {
         t = i*pathLen/nsteps;
         PolygonalMesh meshBt = meshB.copy();
         meshBt.transform (
            new RigidTransform3d (-t*dir.x, -t*dir.y, -t*dir.z));
         PolygonalMesh isect = myIntersector.findIntersection (result, meshBt);
         double vol = (isect == null ? 0 : isect.computeVolume());
         if (vol > 1e-10) {
            String msg =
               name + ": B intersects result at t=" + t + ", volume=" + vol;
            if (myLenient) {
               System.out.println ("  " + msg);
            }
            else {
               throw new TestException (msg);
            }
         }
      }
      // write the recessed mesh at the end of the insertion path
      String tstr = (t == Math.rint(t) ? Long.toString((long)t) : ""+t);
      writeMesh (result, myOutputDir, name + "_recess_" + tstr + ".obj");
      return removed;
   }

   /**
    * Names of the B meshes used by the tests, as accepted by {@link
    * #createMeshB}.
    */
   public static final String[] TEST_NAMES = new String[] {
      "cylinder", "torus", "tiltedTorus20", "tiltedTorus45",
      "tiltedTorus70", "molar", "molar45", "molar90", "malteseCross",
      "sphere", "sideCylinder" };

   /**
    * Returns the insertion direction u for the named test.
    */
   public static Vector3d getInsertionDir (String name) {
      if (name.equals ("sphere")) {
         return new Vector3d (1, 1, -3);
      }
      else {
         return new Vector3d (0, 0, -1);
      }
   }

   /**
    * Creates mesh B for the named test (see {@link #TEST_NAMES}), at its
    * final (fully inserted) position with respect to the block returned by
    * {@link #createBlock}.
    */
   public static PolygonalMesh createMeshB (String name) {
      PolygonalMesh meshB;
      if (name.equals ("cylinder")) {
         // bottom 0.25 below the top of the block
         meshB = MeshFactory.createCylinder (0.5, 1.0, 32, 4, 8);
         meshB.transform (new RigidTransform3d (0, 0, 1.25));
      }
      else if (name.equals ("sideCylinder")) {
         // cylinder lying on its side, inserted to half its radius
         meshB = MeshFactory.createCylinder (0.5, 1.5, 32, 4, 6);
         RigidTransform3d T = new RigidTransform3d (0, 0, 1.25);
         T.R.setRpy (0, Math.toRadians(90), 0);
         meshB.transform (T);
      }
      else if (name.equals ("torus")) {
         // bottom 0.55 below the top of the block
         meshB = MeshFactory.createTorus (1.0, 0.3, 32, 16);
         meshB.transform (new RigidTransform3d (0, 0, 0.75));
      }
      else if (name.equals ("wideTorus")) {
         // torus wider than the block, tilted 20 degrees about x, whose
         // tube passes in and out through the sides of the block
         meshB = MeshFactory.createTorus (2.4, 0.3, 64, 16);
         RigidTransform3d T = new RigidTransform3d (0, 0, 0.9);
         T.R.setRpy (0, 0, Math.toRadians(20));
         meshB.transform (T);
      }
      else if (name.startsWith ("tiltedTorus")) {
         // torus tilted about x
         int deg = Integer.parseInt (name.substring (11));
         meshB = MeshFactory.createTorus (1.0, 0.3, 32, 16);
         RigidTransform3d T = new RigidTransform3d (0, 0, 1.0);
         T.R.setRpy (0, 0, Math.toRadians(deg));
         meshB.transform (T);
      }
      else if (name.startsWith ("molar")) {
         // flipped about x so that its crown points down, and then rotated
         // by a further deg degrees about x
         int deg =
            (name.length() > 5 ? Integer.parseInt (name.substring (5)) : 0);
         double depth = (deg == 45 ? 0.5 : 1.0);
         String fileName = PathFinder.getSourceRelativePath (
            MeshFactory.class, "sampleData/molar2.2.obj");
         try {
            meshB = new PolygonalMesh (fileName);
         }
         catch (IOException e) {
            throw new IllegalStateException (
               "can't read " + fileName + ": " + e);
         }
         RigidTransform3d T = new RigidTransform3d();
         T.R.setRpy (0, 0, Math.toRadians(180+deg));
         meshB.transform (T);
         // center in x and y, with the bottom depth below the top of the
         // block
         Point3d pmin = new Point3d();
         Point3d pmax = new Point3d();
         meshB.getWorldBounds (pmin, pmax);
         meshB.transform (new RigidTransform3d (
            -(pmin.x+pmax.x)/2, -(pmin.y+pmax.y)/2, 1-depth-pmin.z));
      }
      else if (name.equals ("malteseCross")) {
         meshB = createMalteseCross (1.0, 0.15);
         meshB.transform (new RigidTransform3d (0, 0, 0.7));
      }
      else if (name.equals ("sphere")) {
         // bottom 1.0 below the top of the block
         meshB = MeshFactory.createSphere (0.6, 24);
         meshB.transform (new RigidTransform3d (0.3, -0.2, 0.6));
      }
      else {
         throw new IllegalArgumentException ("unknown test name " + name);
      }
      return meshB;
   }

   /**
    * Cylindrical peg along u. The lateral offset of a regular n-gon with
    * mitered corners is exact, so the removed volume is known.
    */
   void testCylinder() {
      int n = 32;
      double r = 0.5;
      double depth = 0.25;
      PolygonalMesh meshB = createMeshB ("cylinder");
      RecessBuilder builder = new RecessBuilder();
      double removed =
         testRecess ("cylinder", meshB, new Vector3d (0, 0, -1), builder);
      double a = r*Math.cos(Math.PI/n) + myClearance;
      double check = n*Math.tan(Math.PI/n)*a*a*(depth+myClearance);
      if (Math.abs(removed-check) > 1e-8) {
         throw new TestException (
            "cylinder: removed volume "+removed+", expected "+check);
      }
   }

   /**
    * Torus with its axis along u.
    */
   void testTorus() {
      PolygonalMesh meshB = createMeshB ("torus");
      RecessBuilder builder = new RecessBuilder();
      testRecess ("torus", meshB, new Vector3d (0, 0, -1), builder);
   }

   /**
    * Torus tilted about x, so that its leading faces form a single patch
    * which overlaps itself in projection and must be divided.
    */
   void testTiltedTorus (int deg) {
      String name = "tiltedTorus" + deg;
      PolygonalMesh meshB = createMeshB (name);
      RecessBuilder builder = new RecessBuilder();
      testRecess (name, meshB, new Vector3d (0, 0, -1), builder);
      if (builder.numSplits() == 0 &&
          myMethod == RecessBuilder.Method.UNION) {
         throw new TestException (name + ": expected patch splits");
      }
   }

   /**
    * Molar tooth, flipped about x so that its crown points down, and then
    * rotated by a further deg degrees about x.
    */
   void testMolar (int deg) {
      String name = (deg == 0 ? "molar" : "molar" + deg);
      PolygonalMesh meshB = createMeshB (name);
      RecessBuilder builder = new RecessBuilder();
      testRecess (name, meshB, new Vector3d (0, 0, -1), builder);
   }

   /**
    * Creates an extruded Maltese cross in the x-y plane, with thickness h
    * and base at z = 0, triangulated isotropically with edge length len.
    * Each arm widens from a small central square to a notched (swallowtail)
    * end. The caps are built from convex pieces (four central quads plus
    * two half-arm quads per arm), as required by
    * MeshFactory.triangulateIsotropically().
    */
   static PolygonalMesh createMalteseCross (double h, double len) {
      double c = 0.15;  // half-width of the central square
      double L = 1.2;   // distance to the outer arm corners
      double W = 0.7;   // half-width of the arm ends
      double n = 0.35;  // depth of the end notches
      PolygonalMesh mesh = new PolygonalMesh();
      // 2D points for the +x arm, rotated by 90 degree steps for the others
      double[][] arm = new double[][] {
         {c, -c}, {L, -W}, {L-n, 0}, {L, W}, {c, 0} };
      // indices: 0 = origin, then for each arm k the 5 points above
      ArrayList<double[]> pts = new ArrayList<>();
      pts.add (new double[] {0, 0});
      for (int k=0; k<4; k++) {
         double cs = Math.cos (k*Math.PI/2);
         double sn = Math.sin (k*Math.PI/2);
         for (double[] p : arm) {
            pts.add (new double[] {
                  Math.rint(1e12*(cs*p[0]-sn*p[1]))/1e12,
                  Math.rint(1e12*(sn*p[0]+cs*p[1]))/1e12 });
         }
      }
      int np = pts.size();
      for (double[] p : pts) {
         mesh.addVertex (p[0], p[1], 0);
      }
      for (double[] p : pts) {
         mesh.addVertex (p[0], p[1], h);
      }
      // cap polygons, counter-clockwise in x-y
      ArrayList<int[]> caps = new ArrayList<>();
      for (int k=0; k<4; k++) {
         int b = 1+5*k;          // first point of arm k
         int bn = 1+5*((k+1)%4); // first point of arm k+1
         // lower and upper half-arm quads
         caps.add (new int[] { b, b+1, b+2, b+4 });
         caps.add (new int[] { b+4, b+2, b+3, bn });
         // central quad between this arm and the next
         caps.add (new int[] { 0, b+4, bn, bn+4 });
      }
      for (int[] cap : caps) {
         int m = cap.length;
         int[] top = new int[m];
         int[] bot = new int[m];
         for (int i=0; i<m; i++) {
            top[i] = cap[i] + np;
            bot[i] = cap[m-1-i];
         }
         mesh.addFace (top);
         mesh.addFace (bot);
      }
      // side walls, around the counter-clockwise outline
      ArrayList<Integer> outline = new ArrayList<>();
      for (int k=0; k<4; k++) {
         for (int i=0; i<4; i++) {
            outline.add (1+5*k+i);
         }
      }
      for (int i=0; i<outline.size(); i++) {
         int a = outline.get(i);
         int b = outline.get((i+1)%outline.size());
         mesh.addFace (new int[] { a, b, b+np, a+np });
      }
      // triangulateIsotropically() randomly perturbs its points, so seed the
      // generator to make the mesh repeatable
      RandomGenerator.setSeed (0x1234);
      return weldVertices (
         MeshFactory.triangulateIsotropically (mesh, len), 1e-6);
   }

   /**
    * Returns a copy of a mesh in which vertices within distance tol of each
    * other are welded together. Needed after
    * MeshFactory.triangulateIsotropically(), whose gridded vertex map can
    * fail to merge the copies of a shared edge point computed by adjacent
    * faces when the point lies on a grid rounding boundary.
    */
   static PolygonalMesh weldVertices (PolygonalMesh mesh, double tol) {
      PolygonalMesh welded = new PolygonalMesh();
      HashMap<String,ArrayList<Vertex3d>> cells = new HashMap<>();
      Vertex3d[] vmap = new Vertex3d[mesh.numVertices()];
      for (Vertex3d v : mesh.getVertices()) {
         Point3d p = v.getPosition();
         long cx = (long)Math.floor (p.x/tol);
         long cy = (long)Math.floor (p.y/tol);
         long cz = (long)Math.floor (p.z/tol);
         Vertex3d match = null;
         // search this cell and its neighbors
         for (long i=cx-1; i<=cx+1 && match==null; i++) {
            for (long j=cy-1; j<=cy+1 && match==null; j++) {
               for (long k=cz-1; k<=cz+1 && match==null; k++) {
                  ArrayList<Vertex3d> list = cells.get (i+" "+j+" "+k);
                  if (list != null) {
                     for (Vertex3d w : list) {
                        if (w.getPosition().distance (p) <= tol) {
                           match = w;
                           break;
                        }
                     }
                  }
               }
            }
         }
         if (match == null) {
            match = welded.addVertex (new Point3d (p));
            cells.computeIfAbsent (
               cx+" "+cy+" "+cz, key -> new ArrayList<>()).add (match);
         }
         vmap[v.getIndex()] = match;
      }
      for (Face f : mesh.getFaces()) {
         Vertex3d[] vtxs = f.getVertices();
         Vertex3d[] wvtxs = new Vertex3d[vtxs.length];
         for (int i=0; i<vtxs.length; i++) {
            wvtxs[i] = vmap[vtxs[i].getIndex()];
         }
         welded.addFace (wvtxs);
      }
      return welded;
   }

   /**
    * Extruded Maltese cross, with its axis along u.
    */
   void testMalteseCross() {
      PolygonalMesh meshB = createMeshB ("malteseCross");
      if (!meshB.isClosed() || !meshB.isManifold()) {
         throw new TestException (
            "malteseCross: B is not closed and manifold");
      }
      RecessBuilder builder = new RecessBuilder();
      testRecess ("malteseCross", meshB, new Vector3d (0, 0, -1), builder);
   }

   /**
    * Torus wider than the block, so that leading faces lying laterally
    * outside the block are pruned. Checks that pruning occurs and does not
    * change the removed volume.
    */
   void testWideTorus() {
      PolygonalMesh meshB = createMeshB ("wideTorus");
      Vector3d u = new Vector3d (0, 0, -1);
      RecessBuilder builder = new RecessBuilder();
      double removed = testRecess ("wideTorus", meshB, u, builder);
      if (builder.numPrunedFaces() == 0) {
         throw new TestException ("wideTorus: expected pruned faces");
      }
      builder = new RecessBuilder();
      builder.setPruneLeadingFaces (false);
      double check = testRecess ("wideTorusNoPrune", meshB, u, builder);
      // pruning raises the level at which the swept volume is truncated,
      // which changes the discretization of its walls, and hence the
      // reconditioning applied before the offset
      if (Math.abs (removed-check) > 1e-6*check) {
         throw new TestException (
            "wideTorus: removed volume "+removed+
            ", without pruning "+check);
      }
   }

   /**
    * Sphere inserted along an oblique direction.
    */
   void testObliqueSphere() {
      PolygonalMesh meshB = createMeshB ("sphere");
      RecessBuilder builder = new RecessBuilder();
      testRecess ("sphere", meshB, getInsertionDir ("sphere"), builder);
   }

   public void test() {
      testCylinder();
      testTorus();
      testTiltedTorus (20);
      testTiltedTorus (45);
      testTiltedTorus (70);
      testMolar (0);
      testMolar (45);
      testMolar (90);
      testMalteseCross();
      testObliqueSphere();
      testWideTorus();
   }

   public static void main (String[] args) {
      StringHolder outputDir = new StringHolder();
      StringHolder inputDir = new StringHolder();
      StringHolder method = new StringHolder ("sweep");
      DoubleHolder clearance = new DoubleHolder (0.02);
      BooleanHolder verbose = new BooleanHolder (false);
      DoubleHolder reconTol = new DoubleHolder (-1);
      BooleanHolder checkDegenerate = new BooleanHolder (false);

      ArgParser parser = new ArgParser (
         "java maspack.collision.RecessBuilderTest [options]");
      parser.addOption (
         "-outputDir %s #write each recessed mesh to this directory",
         outputDir);
      parser.addOption (
         "-inputDir %s #write each mesh B to this directory", inputDir);
      parser.addOption (
         "-method %s{sweep,union} #method used to build the swept volume",
         method);
      parser.addOption (
         "-clearance %f #clearance between B and the recess", clearance);
      parser.addOption (
         "-verbose %v #print builder diagnostics, volumes and times",
         verbose);
      parser.addOption (
         "-reconTol %f #relative reconditioning tolerance for the "+
         "builder's intersector (default: builder default)", reconTol);
      parser.addOption (
         "-checkDegenerate %v #fail if a result has duplicate vertices "+
         "or zero-area faces", checkDegenerate);

      String[] unmatched = parser.matchAllArgs (args, 0, 0);
      if (unmatched != null) {
         System.out.println (
            "Warning: the following arguments were unmatched. " +
            "Run with -help to see options");
         for (String arg : unmatched) {
            System.out.println ("  "+arg);
         }
      }

      RecessBuilderTest tester = new RecessBuilderTest();
      if (outputDir.value != null) {
         tester.myOutputDir = new File (outputDir.value);
         tester.myOutputDir.mkdirs();
      }
      if (inputDir.value != null) {
         tester.myInputDir = new File (inputDir.value);
         tester.myInputDir.mkdirs();
      }
      tester.myMethod =
         RecessBuilder.Method.valueOf (method.value.toUpperCase());
      tester.myClearance = clearance.value;
      tester.myVerbose = verbose.value;
      tester.myReconTol = reconTol.value;
      tester.myCheckDegenerate = checkDegenerate.value;
      tester.runtest();
   }
}
