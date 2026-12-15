/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import java.util.*;
import java.io.File;
import java.io.IOException;

import maspack.matrix.*;
import maspack.geometry.*;
import maspack.util.*;
import maspack.collision.SurfaceMeshIntersector.RegionType;

/**
 * Tests {@link CSGBuilder}: its public API, and its engine (also used by
 * {@link SurfaceMeshIntersector} when the new engine is selected) on constructed
 * mesh pairs, including degenerate configurations, open meshes and
 * determinism checks. Each result is checked for closedness and
 * manifoldness (for closed inputs), volume identities, and the engine's
 * invariant counters.
 */
public class CSGBuilderTest extends UnitTest {

   boolean myVerbose = false;
   double myReconTol = 0;
   int myNumChecks = 0;
   int myNumFailures = 0;
   ArrayList<String> myFailures = new ArrayList<>();
   boolean myFailFast = false;

   static final String[] OP_NAMES = { "U", "I", "D01", "D10" };
   static final RegionType[][] OP_REGIONS = new RegionType[][] {
      { RegionType.OUTSIDE, RegionType.OUTSIDE },
      { RegionType.INSIDE, RegionType.INSIDE },
      { RegionType.OUTSIDE, RegionType.INSIDE },
      { RegionType.INSIDE, RegionType.OUTSIDE } };

   static double volume (PolygonalMesh mesh) {
      return mesh.numFaces() == 0 ? 0 : mesh.computeVolume();
   }

   /**
    * Result of one CSG operation, with the engine that produced it.
    */
   static class OpResult {
      PolygonalMesh mesh;
      CSGBuilder csg;
   }

   OpResult runOp (
      PolygonalMesh mesh0, PolygonalMesh mesh1,
      RegionType r0, RegionType r1) {
      SurfaceMeshIntersector smi = new SurfaceMeshIntersector();
      smi.setReconditionTol (myReconTol);
      boolean saveEngine = SurfaceMeshIntersector.csgUseNewEngine;
      boolean saveCheck = SurfaceMeshIntersector.csgCheck;
      SurfaceMeshIntersector.csgUseNewEngine = true;
      SurfaceMeshIntersector.csgCheck = true;
      OpResult res = new OpResult();
      try {
         if (r0 == RegionType.OUTSIDE && r1 == RegionType.OUTSIDE) {
            res.mesh = smi.findUnion (mesh0, mesh1);
         }
         else if (r0 == RegionType.INSIDE && r1 == RegionType.INSIDE) {
            res.mesh = smi.findIntersection (mesh0, mesh1);
         }
         else if (r0 == RegionType.OUTSIDE && r1 == RegionType.INSIDE) {
            res.mesh = smi.findDifference01 (mesh0, mesh1);
         }
         else if (r0 == RegionType.INSIDE && r1 == RegionType.OUTSIDE) {
            res.mesh = smi.findDifference10 (mesh0, mesh1);
         }
         else if (r1 == RegionType.NONE) {
            res.mesh = (r0 == RegionType.INSIDE ?
                        smi.findMesh0Inside (mesh0, mesh1) :
                        smi.findMesh0Outside (mesh0, mesh1));
         }
         else {
            res.mesh = (r1 == RegionType.INSIDE ?
                        smi.findMesh1Inside (mesh0, mesh1) :
                        smi.findMesh1Outside (mesh0, mesh1));
         }
      }
      finally {
         SurfaceMeshIntersector.csgUseNewEngine = saveEngine;
         SurfaceMeshIntersector.csgCheck = saveCheck;
      }
      res.csg = smi.myLastCSG;
      return res;
   }

   void fail (String msg) {
      myNumFailures++;
      myFailures.add (msg);
      if (myVerbose) {
         System.out.println ("FAIL: " + msg);
      }
      if (myFailFast) {
         throw new TestException (msg);
      }
   }

   /**
    * Runs the four boolean operations on a pair of closed meshes, in both
    * orders, and checks the results. Returns the results for mesh0 op
    * mesh1 (U, I, D01, D10).
    */
   PolygonalMesh[] checkPair (
      String label, PolygonalMesh mesh0, PolygonalMesh mesh1) {
      PolygonalMesh[] res = checkOrderedPair (label, mesh0, mesh1);
      checkOrderedPair (label+"(rev)", mesh1, mesh0);
      return res;
   }

   PolygonalMesh[] checkOrderedPair (
      String label, PolygonalMesh mesh0, PolygonalMesh mesh1) {
      PolygonalMesh[] res = new PolygonalMesh[4];
      double[] vol = new double[4];
      boolean ok = true;
      for (int k=0; k<4; k++) {
         String name = label + " " + OP_NAMES[k];
         myNumChecks++;
         OpResult r;
         try {
            r = runOp (mesh0, mesh1, OP_REGIONS[k][0], OP_REGIONS[k][1]);
         }
         catch (Exception e) {
            e.printStackTrace();
            fail (name + ": exception " + e);
            ok = false;
            continue;
         }
         res[k] = r.mesh;
         vol[k] = volume (r.mesh);
         if (r.csg != null && r.csg.numInvariantErrors() > 0) {
            fail (name + ": invariants: " + r.csg.countsString());
            ok = false;
         }
         if (r.mesh.numFaces() > 0 && !r.mesh.isClosed()) {
            fail (name + ": not closed: " + r.csg.countsString());
            ok = false;
         }
         if (myVerbose) {
            System.out.printf (
               "  %-28s faces %5d vol %.12g %s\n", name,
               r.mesh.numFaces(), vol[k],
               r.csg != null ? r.csg.countsString() : "");
         }
      }
      double volA = volume (mesh0);
      double volB = volume (mesh1);
      double tol = (myReconTol > 0 ? 1e-9 : 1e-11)*Math.max (volA, volB);
      if (Math.abs (vol[0] + vol[1] - volA - volB) > tol) {
         fail (label + ": vol(U)+vol(I) - vol(A)-vol(B) = " +
               (vol[0] + vol[1] - volA - volB));
      }
      if (Math.abs (vol[2] - (volA - vol[1])) > tol) {
         fail (label + ": vol(A-B) - (vol(A)-vol(I)) = " +
               (vol[2] - (volA - vol[1])));
      }
      if (Math.abs (vol[3] - (volB - vol[1])) > tol) {
         fail (label + ": vol(B-A) - (vol(B)-vol(I)) = " +
               (vol[3] - (volB - vol[1])));
      }
      return res;
   }

   static PolygonalMesh box (
      double wx, double wy, double wz, double x, double y, double z) {
      return MeshFactory.createBox (wx, wy, wz, x, y, z);
   }

   static PolygonalMesh transformed (
      PolygonalMesh mesh, RigidTransform3d T) {
      PolygonalMesh m = mesh.clone();
      m.transform (T);
      return m;
   }

   static RigidTransform3d pose (
      double x, double y, double z, double rx, double ry, double rz,
      double deg) {
      return new RigidTransform3d (x, y, z, rx, ry, rz, Math.toRadians(deg));
   }

   /**
    * Constructed pairs (scenario B).
    */
   void testConstructedPairs() {
      PolygonalMesh A = box (1, 1, 1, 0, 0, 0);
      // generic
      checkPair ("generic", A, transformed (
                    A, pose (0.3, 0.4, 0.5, 1, 2, 3, 27)));
      // touching at a full face, outside
      checkPair ("faceTouch", A, box (1, 1, 1, 1, 0, 0));
      // flush inside at one face
      checkPair ("faceFlush", A, box (0.5, 0.5, 0.5, 0.25, 0, 0));
      // partial face overlap, different triangulations
      checkPair ("partialFace", A, MeshFactory.createBox (
                    1, 1, 1, new Point3d (0.5, 0.3, 0.2), 3, 2, 4));
      // identical
      checkPair ("identical", A, A.clone());
      // vertex on vertex, edge on edge, touching
      checkPair ("vertexTouch", A, box (1, 1, 1, 1, 1, 1));
      checkPair ("edgeTouch", A, box (1, 1, 1, 1, 1, 0));
      // overlapping with coincident edges and vertices
      checkPair ("vertexOnVertex", A, box (1, 1, 1, 0.5, 0.5, 0.5));
      checkPair ("edgeOnEdge", A, box (1, 1, 1, 0.5, 0.5, 0));
      // vertex on face: tetrahedron-like poke with rotated box
      checkPair ("vertexOnFace", A, transformed (
                    box (1, 1, 1, 0, 0, 0),
                    pose (0.5+Math.sqrt(3)/2, 0, 0, 1, 1, 0, 45)));
      // nested, disjoint
      checkPair ("nested", A, box (0.5, 0.5, 0.5, 0.1, 0, 0));
      checkPair ("disjoint", A, box (1, 1, 1, 3, 0, 0));
      // multi-component
      PolygonalMesh two = box (0.4, 0.4, 0.4, -0.6, 0, 0);
      two.addMesh (box (0.4, 0.4, 0.4, 0.6, 0, 0));
      checkPair ("multiComp", two, transformed (
                    A, pose (0, 0.3, 0.2, 0, 0, 1, 10)));
      // torus vs box
      PolygonalMesh torus = MeshFactory.createTorus (1.0, 0.3, 24, 12);
      checkPair ("torusBox", torus, box (0.6, 3, 0.4, 1, 0, 0.1));
      // cylinder through one face interior: floating loops
      PolygonalMesh cyl = MeshFactory.createCylinder (0.2, 3, 16, 1, 1);
      checkPair ("cylinderThrough", A, transformed (
                    cyl, pose (0.05, -0.03, 0, 0, 0, 1, 0)));
      checkPair ("cylinderInto", A, transformed (
                    cyl, pose (0.05, -0.03, 1.5, 0, 0, 1, 0)));
   }

   /**
    * Checks the counts for single-region operations, whose results are
    * open.
    */
   void testNoneRegions() {
      PolygonalMesh A = box (1, 1, 1, 0, 0, 0);
      PolygonalMesh B = transformed (A, pose (0.3, 0.4, 0.5, 1, 2, 3, 27));
      RegionType[] types = new RegionType[] {
         RegionType.INSIDE, RegionType.OUTSIDE };
      PolygonalMesh[] in = new PolygonalMesh[2];
      PolygonalMesh[] out = new PolygonalMesh[2];
      for (int m=0; m<2; m++) {
         for (RegionType t : types) {
            myNumChecks++;
            OpResult r = (m == 0 ?
                          runOp (A, B, t, RegionType.NONE) :
                          runOp (A, B, RegionType.NONE, t));
            if (r.csg.numInvariantErrors() > 0) {
               fail ("none m"+m+" "+t+": "+r.csg.countsString());
            }
            if (t == RegionType.INSIDE) {
               in[m] = r.mesh;
            }
            else {
               out[m] = r.mesh;
            }
         }
      }
      // area of inside + outside parts equals the input area
      for (int m=0; m<2; m++) {
         double a = (m == 0 ? A : B).computeArea();
         double ain = in[m].computeArea();
         double aout = out[m].computeArea();
         if (Math.abs (ain + aout - a) > 1e-10*a) {
            fail ("none m"+m+": area in+out - area = "+(ain+aout-a));
         }
      }
   }

   /**
    * Checks a NONE operation on flush (coplanar) faces against the
    * convention of CSGBuilder.offsetSign: mesh 0 is shrunk for (INSIDE,
    * NONE), (OUTSIDE, NONE) and (NONE, INSIDE), and grown for (NONE,
    * OUTSIDE).
    */
   void checkNoneFlush (
      String name, PolygonalMesh A, PolygonalMesh B,
      RegionType r0, RegionType r1, double expectedArea) {
      myNumChecks++;
      OpResult r = runOp (A, B, r0, r1);
      String label = "none flush "+name+" ("+r0+","+r1+")";
      if (r.csg == null || r.csg.numInvariantErrors() > 0) {
         fail (label+": "+(r.csg != null ? r.csg.countsString() : "no csg"));
         return;
      }
      double area = r.mesh.numFaces() == 0 ? 0 : r.mesh.computeArea();
      if (Math.abs (area - expectedArea) > 1e-8*Math.max(1,expectedArea)) {
         fail (label+": area "+area+", expected "+expectedArea);
      }
   }

   /**
    * RegionType NONE with flush faces: A is a unit cube at the origin.
    * "same": B (0.6 x 2 x 2, x in [-0.1,0.5]) shares A's +x face plane
    * with the same outward normal, its face covering A's. "opposite": B
    * (1 x 2 x 2, x in [0.5,1.5]) touches A's +x face with its -x face.
    */
   void testNoneFlushFaces() {
      RegionType I = RegionType.INSIDE, O = RegionType.OUTSIDE;
      RegionType N = RegionType.NONE;
      PolygonalMesh A = box (1, 1, 1, 0, 0, 0);
      PolygonalMesh Bs = box (0.6, 2, 2, 0.2, 0.1, 0.1);
      PolygonalMesh Bo = box (1, 2, 2, 1.0, 0.1, 0.1);
      // same normals; A shrunk: A's +x face (1) and the four side strips
      // for x in [-0.1,0.5] (4*0.6) are inside B
      checkNoneFlush ("same", A, Bs, I, N, 3.4);
      checkNoneFlush ("same", A, Bs, O, N, 2.6);
      // B's parts: area 12.8; the part of its -x face inside A has area 1,
      // the flush part of its +x face (area 1) is outside shrunk A and
      // inside grown A, so it is in neither part
      checkNoneFlush ("same", A, Bs, N, I, 1.0);
      checkNoneFlush ("same", A, Bs, N, O, 10.8);
      // opposite normals; shrunk A does not reach B
      checkNoneFlush ("opposite", A, Bo, I, N, 0.0);
      checkNoneFlush ("opposite", A, Bo, O, N, 6.0);
      // B's parts: area 16; the contact patch (1) is outside shrunk A and
      // inside grown A
      checkNoneFlush ("opposite", A, Bo, N, I, 0.0);
      checkNoneFlush ("opposite", A, Bo, N, O, 15.0);
   }

   // ------------------------------------------------------------------
   // Kernel (scan vs brute force)
   // ------------------------------------------------------------------

   /**
    * Compares the edge-face hits found by CSGKernel.scan with a brute
    * force test of every edge against every face of the other mesh, using
    * the same predicates, for the given offset sign of mesh0 (0 for no
    * offset). Hits are compared with their crossing signs.
    */
   void checkKernel (
      String label, PolygonalMesh mesh0, PolygonalMesh mesh1, int sgn) {
      myNumChecks++;
      CSGBuilder.MeshData[] M = new CSGBuilder.MeshData[] {
         new CSGBuilder.MeshData (mesh0, 0, 0),
         new CSGBuilder.MeshData (mesh1, 1, mesh0.numVertices()) };
      double maxLen = 2*Math.max (
         maspack.render.RenderableUtils.getRadius (mesh0),
         maspack.render.RenderableUtils.getRadius (mesh1));
      CSGPredicates preds = (sgn != 0 ?
         new CSGPredicates (mesh0, M[0].pos, sgn) :
         new CSGPredicates (mesh0.numVertices(), null));
      HashSet<String> brute = new HashSet<>();
      for (int m=0; m<2; m++) {
         CSGBuilder.MeshData E = M[m], F = M[1-m];
         for (int e=0; e<E.numEdges(); e++) {
            int he = E.edgeHe[e];
            int vt = E.tail (he), vh = E.head (he);
            for (int f=0; f<F.numFaces(); f++) {
               int[] fv = F.faceVtxs;
               int b = F.vtxBase;
               int sigma = preds.intersectSegmentTriangle (
                  E.vtxBase+vt, E.pos[vt], E.vtxBase+vh, E.pos[vh],
                  b+fv[3*f], F.pos[fv[3*f]], b+fv[3*f+1], F.pos[fv[3*f+1]],
                  b+fv[3*f+2], F.pos[fv[3*f+2]], null, null);
               if (sigma != 0) {
                  brute.add (m+":"+e+":"+f+":"+sigma);
               }
            }
         }
      }
      final HashSet<String> scan = new HashSet<>();
      final int[] dups = new int[1];
      BVTree t0 = mesh0.createBVTree (BVTree.Type.AABB);
      BVTree t1 = mesh1.createBVTree (BVTree.Type.AABB);
      CSGKernel kernel = new CSGKernel (M[0], M[1], t0, t1, maxLen, preds);
      ArrayList<BVNode> n0 = new ArrayList<>(), n1 = new ArrayList<>();
      t0.intersectTree (n0, n1, t1);
      kernel.scan (new CSGKernel.HitHandler() {
         public void hit (
            int em, int e, int f, int sigma, double s, double sErr,
            Point3d pos) {
            if (!scan.add (em+":"+e+":"+f+":"+sigma)) {
               dups[0]++;
            }
         }
      }, n0, n1);
      if (!scan.equals (brute) || dups[0] > 0) {
         HashSet<String> missing = new HashSet<>(brute);
         missing.removeAll (scan);
         HashSet<String> extra = new HashSet<>(scan);
         extra.removeAll (brute);
         fail ("kernel "+label+" sgn="+sgn+": brute "+brute.size()+
               " scan "+scan.size()+" missing "+missing.size()+
               " extra "+extra.size()+" duplicates "+dups[0]);
      }
   }

   /**
    * Kernel scan vs brute force (scenario A) on the constructed pairs,
    * which include coplanar and coincident features, with both offset
    * signs and with no offset.
    */
   void testKernel() {
      PolygonalMesh A = box (1, 1, 1, 0, 0, 0);
      PolygonalMesh[] Bs = new PolygonalMesh[] {
         transformed (A, pose (0.3, 0.4, 0.5, 1, 2, 3, 27)),
         box (1, 1, 1, 1, 0, 0),
         box (0.5, 0.5, 0.5, 0.25, 0, 0),
         MeshFactory.createBox (1, 1, 1, new Point3d (0.5, 0.3, 0.2), 3, 2, 4),
         A.clone(),
         box (1, 1, 1, 1, 1, 1),
         box (1, 1, 1, 0.5, 0.5, 0),
         transformed (MeshFactory.createCylinder (0.2, 3, 16, 1, 1),
                      pose (0.05, -0.03, 0, 0, 0, 1, 0)),
      };
      String[] names = new String[] {
         "generic", "faceTouch", "faceFlush", "partialFace", "identical",
         "vertexTouch", "edgeOnEdge", "cylinderThrough" };
      for (int i=0; i<Bs.length; i++) {
         for (int sgn=-1; sgn<=1; sgn++) {
            checkKernel (names[i], A, Bs[i], sgn);
         }
      }
   }

   // ------------------------------------------------------------------
   // Open meshes
   // ------------------------------------------------------------------

   static PolygonalMesh removeFaces (PolygonalMesh mesh, Vector3d dir, double cut) {
      PolygonalMesh m = mesh.clone();
      ArrayList<Face> rem = new ArrayList<>();
      Point3d c = new Point3d();
      for (Face f : m.getFaces()) {
         f.computeCentroid (c);
         if (c.dot (dir) > cut) {
            rem.add (f);
         }
      }
      m.removeFaces (rem);
      m.removeDisconnectedVertices();
      return m;
   }

   /**
    * Runs the four operations on a pair with at least one open mesh, whose
    * intersection contours are closed, and checks the invariant counters,
    * that no open-level component needed the majority fallback, and the
    * area identities area(U) + area(I) = area(D01) + area(D10) =
    * area(A) + area(B) (each face of each input goes into exactly one
    * part of each pair), less {@code flushArea} for D01 + D10: flush faces
    * with the same normals are in neither difference, since D01 and D10
    * offset mesh0 in opposite directions.
    */
   void checkOpenPair (
      String label, PolygonalMesh mesh0, PolygonalMesh mesh1,
      double flushArea) {
      double[] area = new double[4];
      for (int k=0; k<4; k++) {
         String name = "open "+label+" "+OP_NAMES[k];
         myNumChecks++;
         OpResult r = runOp (mesh0, mesh1, OP_REGIONS[k][0], OP_REGIONS[k][1]);
         if (r.csg.numInvariantErrors() > 0 || r.csg.numOpenLevelRanges > 0) {
            fail (name+": "+r.csg.countsString());
         }
         area[k] = r.mesh.numFaces() == 0 ? 0 : r.mesh.computeArea();
         if (myVerbose) {
            System.out.printf (
               "  %-28s faces %5d area %.12g %s\n", name,
               r.mesh.numFaces(), area[k], r.csg.countsString());
         }
      }
      double tot = mesh0.computeArea() + mesh1.computeArea();
      double tol = (myReconTol > 0 ? 1e-6 : 1e-10)*tot;
      if (Math.abs (area[0]+area[1]-tot) > tol ||
          Math.abs (area[2]+area[3]+flushArea-tot) > tol) {
         fail ("open "+label+": area U+I-tot = "+(area[0]+area[1]-tot)+
               ", D01+D10+flush-tot = "+(area[2]+area[3]+flushArea-tot));
      }
   }

   /**
    * Open meshes (scenario I): a cup (unit box without its top) and an
    * open sheet, against closed boxes and each other, posed so that the
    * contours are closed.
    */
   void testOpenMeshes() {
      PolygonalMesh cup = removeFaces (
         MeshFactory.createBox (1, 1, 1, new Point3d(), 4, 4, 4),
         new Vector3d (0, 0, 1), 0.49);
      PolygonalMesh sheet = MeshFactory.createPlane (3, 3, 9, 9);
      PolygonalMesh small = MeshFactory.createBox (
         0.4, 0.3, 0.3, new Point3d(), 3, 2, 2);
      // box poking through a side wall of the cup
      checkOpenPair ("cupBox", cup, transformed (
                        small, pose (0.5, 0.05, -0.1, 1, 2, 3, 20)), 0);
      checkOpenPair ("boxCup", transformed (
                        small, pose (0.5, 0.05, -0.1, 1, 2, 3, 20)), cup, 0);
      // box through the cup's floor, flush with the cup's +x wall: the
      // flush patch is 0.3 x 0.2 on each mesh
      checkOpenPair (
         "cupBoxFlush", cup, box (0.3, 0.3, 0.4, 0.35, 0.1, -0.5), 2*0.06);
      // tilted sheet through a box
      PolygonalMesh tsheet = transformed (sheet, pose (0.1, 0, 0.05, 1, 1, 0, 30));
      checkOpenPair ("sheetBox", tsheet, box (1, 1, 1, 0, 0, 0), 0);
      checkOpenPair ("boxSheet", box (1, 1, 1, 0, 0, 0), tsheet, 0);
      // sheet through the cup's walls, below its rim
      checkOpenPair ("sheetCup", transformed (
                        sheet, pose (0, 0, -0.2, 1, 0, 0, 10)), cup, 0);
   }

   // ------------------------------------------------------------------
   // Determinism
   // ------------------------------------------------------------------

   static boolean identicalMeshes (PolygonalMesh a, PolygonalMesh b) {
      if (a.numVertices() != b.numVertices() ||
          a.numFaces() != b.numFaces()) {
         return false;
      }
      for (int i=0; i<a.numVertices(); i++) {
         if (!a.getVertex(i).pnt.equals (b.getVertex(i).pnt)) {
            return false;
         }
      }
      for (int f=0; f<a.numFaces(); f++) {
         if (!Arrays.equals (a.getFace(f).getVertexIndices(),
                             b.getFace(f).getVertexIndices())) {
            return false;
         }
      }
      return true;
   }

   /**
    * Returns a copy of a triangular mesh with its vertices and faces
    * randomly renumbered, and the starting vertex of each face randomly
    * rotated.
    */
   static PolygonalMesh renumbered (PolygonalMesh m, Random rand) {
      int nv = m.numVertices();
      int[] perm = new int[nv];
      for (int i=0; i<nv; i++) {
         perm[i] = i;
      }
      for (int i=nv-1; i>0; i--) {
         int j = rand.nextInt (i+1);
         int t = perm[i]; perm[i] = perm[j]; perm[j] = t;
      }
      int[] inv = new int[nv];
      for (int i=0; i<nv; i++) {
         inv[perm[i]] = i;
      }
      PolygonalMesh res = new PolygonalMesh();
      for (int i=0; i<nv; i++) {
         res.addVertex (new Point3d (m.getVertex(perm[i]).pnt));
      }
      ArrayList<int[]> faces = new ArrayList<>();
      for (Face f : m.getFaces()) {
         int[] idx = f.getVertexIndices();
         int s = rand.nextInt (3);
         faces.add (new int[] {
               inv[idx[s]], inv[idx[(s+1)%3]], inv[idx[(s+2)%3]] });
      }
      Collections.shuffle (faces, rand);
      for (int[] f : faces) {
         res.addFace (f);
      }
      res.setMeshToWorld (m.getMeshToWorld());
      return res;
   }

   /**
    * Determinism (scenario J): each operation is run twice, each time with
    * a new intersector (so the bounding volume trees are rebuilt), and the
    * outputs must be identical. Then the inputs are randomly renumbered,
    * which changes the symbolic perturbation and the output numbering:
    * the results must still be closed and manifold, with the same volume.
    */
   void testDeterminism() {
      PolygonalMesh A = box (1, 1, 1, 0, 0, 0);
      PolygonalMesh torus = MeshFactory.createTorus (1.0, 0.3, 24, 12);
      PolygonalMesh[][] pairs = new PolygonalMesh[][] {
         { A, transformed (A, pose (0.3, 0.4, 0.5, 1, 2, 3, 27)) },
         { A, box (0.5, 0.5, 0.5, 0.25, 0, 0) },
         { A, MeshFactory.createBox (
               1, 1, 1, new Point3d (0.5, 0.3, 0.2), 3, 2, 4) },
         { torus, box (0.6, 3, 0.4, 1, 0, 0.1) } };
      for (int i=0; i<pairs.length; i++) {
         for (int k=0; k<4; k++) {
            myNumChecks++;
            PolygonalMesh r1 = runOp (
               pairs[i][0], pairs[i][1], OP_REGIONS[k][0], OP_REGIONS[k][1]).mesh;
            PolygonalMesh r2 = runOp (
               pairs[i][0], pairs[i][1], OP_REGIONS[k][0], OP_REGIONS[k][1]).mesh;
            if (!identicalMeshes (r1, r2)) {
               fail ("determinism pair "+i+" "+OP_NAMES[k]+
                     ": outputs differ");
            }
         }
      }
      // renumbered inputs, adding a molar pair
      PolygonalMesh molar = loadMolar();
      PolygonalMesh torus2 = loadPartner ("torus");
      torus2.transform (SurfaceMeshIntersectorBench.randomPose (
                           new Random (11), 0.3));
      ArrayList<PolygonalMesh[]> rpairs = new ArrayList<>();
      rpairs.addAll (Arrays.asList (pairs));
      rpairs.add (new PolygonalMesh[] { molar, torus2 });
      Random rand = new Random (17);
      for (int i=0; i<rpairs.size(); i++) {
         PolygonalMesh A0 = rpairs.get(i)[0];
         PolygonalMesh B0 = rpairs.get(i)[1];
         PolygonalMesh Ar = renumbered (A0, rand);
         PolygonalMesh Br = renumbered (B0, rand);
         double tol = (myReconTol > 0 ? 1e-9 : 1e-11)*Math.max (
            Math.abs (volume (A0)), Math.abs (volume (B0)));
         for (int k=0; k<4; k++) {
            myNumChecks++;
            String name = "renumbered pair "+i+" "+OP_NAMES[k];
            PolygonalMesh r = runOp (
               A0, B0, OP_REGIONS[k][0], OP_REGIONS[k][1]).mesh;
            PolygonalMesh rr = runOp (
               Ar, Br, OP_REGIONS[k][0], OP_REGIONS[k][1]).mesh;
            if (rr.numFaces() > 0 && (!rr.isClosed() || !rr.isManifold())) {
               fail (name+": not closed and manifold");
            }
            double dv = volume (rr) - volume (r);
            if (Math.abs (dv) > tol) {
               fail (name+": volume differs by "+dv);
            }
         }
      }
   }

   static PolygonalMesh loadMolar() {
      try {
         return SurfaceMeshIntersectorBench.loadMolar();
      }
      catch (IOException e) {
         throw new TestException ("can't load molar: "+e);
      }
   }

   static PolygonalMesh loadPartner (String type) {
      try {
         return SurfaceMeshIntersectorBench.pairPartner (type);
      }
      catch (IOException e) {
         throw new TestException ("can't create partner "+type+": "+e);
      }
   }

   static PolygonalMesh makeTool (String kind) {
      try {
         return SurfaceMeshIntersectorBench.makeTool (kind);
      }
      catch (IOException e) {
         throw new TestException ("can't create tool "+kind+": "+e);
      }
   }

   // ------------------------------------------------------------------
   // Subset trees
   // ------------------------------------------------------------------

   /**
    * Results must be identical with and without subset bounding volume
    * trees, which are built for large meshes (here the molar, with 2602
    * faces) that have no up-to-date cached AABB tree.
    */
   void testSubsetTrees() {
      PolygonalMesh molar = loadMolar();
      String[] partners = { "self", "sheet", "torus" };
      Random rand = new Random (3);
      boolean save = CSGBuilder.useSubsetTrees;
      try {
         for (int i=0; i<6; i++) {
            PolygonalMesh B = loadPartner (partners[i%3]);
            B.transform (SurfaceMeshIntersectorBench.randomPose (rand, 0.3));
            for (CSGBuilder.CSGOp op : CSGBuilder.CSGOp.values()) {
               myNumChecks++;
               CSGBuilder.useSubsetTrees = true;
               PolygonalMesh r1 = newBuilder().compute (op, molar, B);
               CSGBuilder.useSubsetTrees = false;
               PolygonalMesh r0 = newBuilder().compute (op, molar, B);
               if (!identicalMeshes (r0, r1)) {
                  fail ("subset trees: pair "+i+" "+op+": outputs differ");
               }
            }
         }
      }
      finally {
         CSGBuilder.useSubsetTrees = save;
      }
   }

   // ------------------------------------------------------------------
   // Output topology
   // ------------------------------------------------------------------

   CSGBuilder newBuilder() {
      CSGBuilder bld = new CSGBuilder();
      bld.setReconditionTol (myReconTol);
      bld.setCheckInvariants (true);
      bld.setFailurePolicy (CSGBuilder.FailurePolicy.ACCEPT);
      return bld;
   }

   /**
    * Checks that the closed and manifold flags of the last operation's
    * stats, which are derived cheaply from the output mesh build, agree
    * with the mesh itself, and that there were no invariant errors.
    */
   void checkTopology (CSGBuilder bld, PolygonalMesh res, String label) {
      myNumChecks++;
      CSGStats s = bld.getLastStats();
      boolean manifold = res.numFaces() == 0 || res.isManifold();
      boolean closed = res.numFaces() == 0 || res.isClosed();
      if (s.isManifold != manifold || s.isClosed != closed) {
         fail ("topology "+label+": stats closed="+s.isClosed+
               " manifold="+s.isManifold+", mesh closed="+closed+
               " manifold="+manifold);
      }
      if (s.numInvariantErrors > 0) {
         fail ("topology "+label+": invariant errors "+s.numInvariantErrors);
      }
   }

   /**
    * Output topology flags over molar pairs (including inverted
    * partners), apply cascades with random tools, and clips by open
    * planes (whose results are open).
    */
   void testOutputTopology() {
      Random rand = new Random (7);
      PolygonalMesh molar = loadMolar();
      String[] partners = { "self", "sheet", "torus" };
      for (int i=0; i<10; i++) {
         PolygonalMesh B = loadPartner (partners[i%3]);
         B.transform (SurfaceMeshIntersectorBench.randomPose (rand, 0.3));
         if (i % 5 == 4) {
            B = flipped (B);
         }
         for (CSGBuilder.CSGOp op : CSGBuilder.CSGOp.values()) {
            CSGBuilder bld = newBuilder();
            checkTopology (bld, bld.compute (op, molar, B), "pair "+i+" "+op);
            bld = newBuilder();
            checkTopology (
               bld, bld.compute (op, B, molar), "pair "+i+"r "+op);
         }
      }
      String[] kinds = {
         "torus", "sheet", "box", "cylinder", "molar", "bigsheet" };
      for (int c=0; c<3; c++) {
         CSGBuilder bld = newBuilder();
         bld.setMesh (molar);
         for (int k=0; k<8; k++) {
            PolygonalMesh tool = makeTool (kinds[rand.nextInt (kinds.length)]);
            tool.transform (SurfaceMeshIntersectorBench.randomPose (rand, 0.3));
            double u = rand.nextDouble();
            CSGBuilder.CSGOp op = (u < 0.7 ? CSGBuilder.CSGOp.SUBTRACT :
                                   u < 0.9 ? CSGBuilder.CSGOp.UNION :
                                   CSGBuilder.CSGOp.INTERSECT);
            if (op == CSGBuilder.CSGOp.INTERSECT) {
               tool = makeTool ("bigbox");
               tool.transform (
                  SurfaceMeshIntersectorBench.randomPose (rand, 0.3));
            }
            bld.apply (op, tool);
            checkTopology (
               bld, bld.getMesh(), "cascade "+c+" step "+k+" "+op);
            if (bld.getMesh().numFaces() == 0) {
               break;
            }
         }
      }
      for (int i=0; i<8; i++) {
         PolygonalMesh plane = MeshFactory.createPlane (3, 3, 12, 12);
         plane.transform (SurfaceMeshIntersectorBench.randomPose (rand, 0.3));
         CSGBuilder bld = newBuilder();
         checkTopology (bld, bld.clip (plane, molar, i%2 == 0), "clip "+i);
      }
   }

   // ------------------------------------------------------------------
   // Regression cases
   // ------------------------------------------------------------------

   /**
    * Mesh pairs that made earlier versions of the CSG code fail, stored in
    * csgTestData as name_A.obj and name_B.obj: all four operations, in
    * both orders, are checked as for the constructed pairs.
    */
   void testRegressionCases() {
      File dir = new File (
         PathFinder.getSourceRelativePath (
            CSGBuilderTest.class, "csgTestData"));
      String[] files = dir.list();
      if (files == null) {
         throw new TestException ("can't find test data in "+dir);
      }
      Arrays.sort (files);
      int ncases = 0;
      for (String fa : files) {
         if (!fa.endsWith ("_A.obj")) {
            continue;
         }
         String name = fa.substring (0, fa.length()-"_A.obj".length());
         try {
            PolygonalMesh A = new PolygonalMesh (new File (dir, fa));
            PolygonalMesh B = new PolygonalMesh (new File (dir, name+"_B.obj"));
            checkPair (name, A, B);
            ncases++;
         }
         catch (IOException e) {
            throw new TestException ("can't read case "+name+": "+e);
         }
      }
      if (ncases == 0) {
         throw new TestException ("no test cases found in "+dir);
      }
   }

   // ------------------------------------------------------------------
   // Public API
   // ------------------------------------------------------------------

   void check (boolean cond, String msg) {
      myNumChecks++;
      if (!cond) {
         fail ("api: " + msg);
      }
   }

   void checkStats (CSGBuilder bld, String label) {
      CSGStats s = bld.getLastStats();
      check (s != null && s.status == CSGStats.Status.OK &&
             s.isClosed && s.isManifold, label + ": stats " + s);
   }

   PolygonalMesh smiResult (
      PolygonalMesh A, PolygonalMesh B, int k, double reconTol) {
      double save = myReconTol;
      myReconTol = reconTol;
      try {
         return runOp (A, B, OP_REGIONS[k][0], OP_REGIONS[k][1]).mesh;
      }
      finally {
         myReconTol = save;
      }
   }

   /**
    * Tests the public CSGBuilder API: agreement with the intersector's CSG
    * methods, var-args operations, apply with poses and sweeps, getMesh
    * semantics, clip, and argument checks.
    */
   void testBuilderApi() {
      PolygonalMesh A = box (1, 1, 1, 0, 0, 0);
      PolygonalMesh B = transformed (A, pose (0.3, 0.4, 0.5, 1, 2, 3, 27));
      PolygonalMesh C = MeshFactory.createBox (
         0.6, 0.6, 1.6, new Point3d (-0.3, 0.2, 0.1), 3, 3, 5);
      PolygonalMesh torus = MeshFactory.createTorus (1.0, 0.3, 24, 12);
      double rtol = CSGBuilder.DEFAULT_RECONDITION_TOL;

      // pair operations agree exactly with the intersector
      CSGBuilder bld = new CSGBuilder();
      PolygonalMesh[][] pairs = new PolygonalMesh[][] {
         { A, B }, { A, C }, { torus, box (0.6, 3, 0.4, 1, 0, 0.1) } };
      for (int i=0; i<pairs.length; i++) {
         PolygonalMesh P = pairs[i][0];
         PolygonalMesh Q = pairs[i][1];
         check (identicalMeshes (bld.union (P, Q), smiResult (P, Q, 0, rtol)),
                "pair "+i+" union differs from SMI");
         checkStats (bld, "pair "+i+" union");
         check (identicalMeshes (
                   bld.intersect (P, Q), smiResult (P, Q, 1, rtol)),
                "pair "+i+" intersect differs from SMI");
         check (identicalMeshes (
                   bld.subtract (P, Q), smiResult (P, Q, 2, rtol)),
                "pair "+i+" subtract differs from SMI");
         check (bld.numSteps() == 1, "pair "+i+" numSteps");
      }

      // var-args
      double tol = 1e-9;
      double vU3 = volume (bld.union (A, B, C));
      check (bld.numSteps() == 2, "union3 numSteps " + bld.numSteps());
      check (bld.getStatus() == CSGStats.Status.OK, "union3 status");
      double vU3s = volume (bld.union (bld.union (A, B), C));
      check (Math.abs (vU3 - vU3s) < tol, "union3 volume " + (vU3-vU3s));
      double vI3 = volume (bld.intersect (A, B, C));
      double vI3s = volume (bld.intersect (bld.intersect (A, B), C));
      check (Math.abs (vI3 - vI3s) < tol, "intersect3 volume " + (vI3-vI3s));
      double vS3 = volume (bld.subtract (A, B, C));
      check (bld.numSteps() == 2, "subtract3 numSteps");
      bld.setSubtractStrategy (CSGBuilder.SubtractStrategy.UNION_FIRST);
      double vS3u = volume (bld.subtract (A, B, C));
      bld.setSubtractStrategy (CSGBuilder.SubtractStrategy.SEQUENTIAL);
      check (Math.abs (vS3 - vS3u) < tol, "subtract3 strategies " + (vS3-vS3u));
      double vAB = volume (bld.union (B, C));
      double vIAB = volume (bld.intersect (A, bld.union (B, C)));
      check (Math.abs (vS3 - (volume(A) - vIAB)) < tol,
             "subtract3 volume identity");
      PolygonalMesh Acopy = bld.union (A);
      check (Acopy != A && identicalMeshes (Acopy, A), "union(A) copy");

      // apply with a pose, compared with a transformed tool
      RigidTransform3d T = pose (0.2, -0.1, 0.3, 1, 1, 0, 15);
      PolygonalMesh tool = box (0.4, 0.4, 2, 0, 0, 0);
      RigidTransform3d T0 = new RigidTransform3d (0.05, 0, 0);
      tool.setMeshToWorld (T0);
      bld.setMesh (A);
      bld.apply (CSGBuilder.CSGOp.SUBTRACT, tool, T);
      check (tool.getMeshToWorld().equals (T0), "tool pose not restored");
      double vPose = volume (bld.getMesh());
      double vRef = volume (bld.subtract (A, transformed (tool, T)));
      check (Math.abs (vPose - vRef) < tol, "pose volume " + (vPose-vRef));

      // sweep, compared with successive posed applies
      ArrayList<RigidTransform3d> sweep = new ArrayList<>();
      for (int i=0; i<4; i++) {
         sweep.add (pose (-0.3+0.2*i, 0.1*i, 0, 0, 0, 1, 10*i));
      }
      bld.setMesh (A);
      bld.apply (CSGBuilder.CSGOp.SUBTRACT, tool, sweep);
      check (bld.numSteps() == 4, "sweep numSteps " + bld.numSteps());
      check (bld.getStatus() == CSGStats.Status.OK, "sweep status");
      PolygonalMesh swept = bld.getMesh();
      check (bld.getMesh() == swept, "getMesh not repeatable");
      CSGBuilder bld2 = new CSGBuilder (A);
      for (RigidTransform3d TTW : sweep) {
         bld2.apply (CSGBuilder.CSGOp.SUBTRACT, tool, TTW);
      }
      check (identicalMeshes (swept, bld2.getMesh()), "sweep differs");
      check (tool.getMeshToWorld().equals (T0), "tool pose not restored");

      // getMesh() returns the current mesh without a copy: changes made
      // before the next apply are seen by it
      Vector3d shift = new Vector3d (0.05, 0, 0);
      swept.translate (shift);
      PolygonalMesh shifted = bld2.getMesh().clone();
      shifted.translate (shift);
      bld.apply (CSGBuilder.CSGOp.UNION, C);
      bld2.setMesh (shifted);
      bld2.apply (CSGBuilder.CSGOp.UNION, C);
      check (identicalMeshes (bld.getMesh(), bld2.getMesh()),
             "change to getMesh() result not seen by apply");
      check (bld.numSteps() == 5, "chain numSteps");
      // ... and after it, the builder no longer uses it
      PolygonalMesh prev = bld.getMesh();
      bld.apply (CSGBuilder.CSGOp.SUBTRACT, B);
      bld2.apply (CSGBuilder.CSGOp.SUBTRACT, B);
      prev.translate (new Vector3d (10, 0, 0));
      check (bld.getMesh() != prev &&
             identicalMeshes (bld.getMesh(), bld2.getMesh()),
             "earlier getMesh() result still used by builder");

      // setMesh copies its argument
      PolygonalMesh Am = A.clone();
      CSGBuilder bld3 = new CSGBuilder (Am);
      Am.translate (new Vector3d (10, 0, 0));
      bld3.apply (CSGBuilder.CSGOp.SUBTRACT, B);
      check (identicalMeshes (bld3.getMesh(), bld.subtract (A, B)),
             "setMesh did not copy");

      // clip, compared with the intersector
      PolygonalMesh sheet = transformed (
         MeshFactory.createPlane (3, 3, 9, 9), pose (0.1, 0, 0.05, 1, 1, 0, 30));
      SurfaceMeshIntersector smi = new SurfaceMeshIntersector();
      smi.setReconditionTol (rtol);
      bld.setMesh (A);
      PolygonalMesh clipIn = bld.clip (sheet, A, true);
      check (identicalMeshes (clipIn, smi.findMesh0Inside (sheet, A)),
             "clip inside differs from SMI");
      CSGStats cs = bld.getLastStats();
      check (cs.status == CSGStats.Status.OK && cs.isManifold && !cs.isClosed,
             "clip stats " + cs);
      PolygonalMesh clipOut = bld.clip (sheet, A, false);
      check (identicalMeshes (clipOut, smi.findMesh0Outside (sheet, A)),
             "clip outside differs from SMI");
      check (bld.numSteps() == 0, "clip changed chain");
      check (Math.abs (clipIn.computeArea() + clipOut.computeArea() -
                       sheet.computeArea()) < 1e-6, "clip areas");

      // quality checking
      bld.setCheckQuality (true);
      bld.union (A, B);
      cs = bld.getLastStats();
      check (cs.numBadTriangles == 0 && cs.numSheetTriangles == 0,
             "quality counts " + cs);
      bld.setCheckQuality (false);

      // argument checks
      CSGBuilder empty = new CSGBuilder();
      check (empty.getMesh() == null, "empty getMesh");
      boolean thrown = false;
      try {
         empty.apply (CSGBuilder.CSGOp.UNION, A);
      }
      catch (IllegalStateException e) {
         thrown = true;
      }
      check (thrown, "apply with no mesh did not throw");
      thrown = false;
      try {
         empty.union (A, (PolygonalMesh)null);
      }
      catch (IllegalArgumentException e) {
         thrown = true;
      }
      check (thrown, "null mesh did not throw");
   }

   // ------------------------------------------------------------------
   // Inverted (inward-facing) closed meshes
   // ------------------------------------------------------------------

   static PolygonalMesh flipped (PolygonalMesh mesh) {
      PolygonalMesh m = mesh.clone();
      m.flip();
      return m;
   }

   /**
    * Checks operations with the inverted mesh Bc = flip(B), which bounds
    * the complement C of the region enclosed by B. The expected volumes
    * follow from A|C = ~(B-A), A&amp;C = A-B, A-C = A&amp;B, C-A = ~(A|B),
    * and ~A &amp; C = ~(A|B), where ~ denotes an inverted result, whose
    * volume is negated. Results are checked for these volumes and for
    * OK, closed and manifold stats.
    */
   void checkInverted (String label, PolygonalMesh A, PolygonalMesh B) {
      PolygonalMesh Ac = flipped (A);
      PolygonalMesh Bc = flipped (B);
      CSGBuilder bld = new CSGBuilder();
      bld.setReconditionTol (myReconTol);
      double volU = volume (bld.union (A, B));
      double volI = volume (bld.intersect (A, B));
      double volAB = volume (bld.subtract (A, B));
      double volBA = volume (bld.subtract (B, A));
      double tol = 1e-9*Math.max (volume (A), volume (B));

      // expected volumes of U, I, D01, D10 for (A, Bc)
      double[] expect = new double[] { -volBA, volAB, volI, -volU };
      for (int k=0; k<4; k++) {
         String name = label + " " + OP_NAMES[k] + " (inverted B)";
         PolygonalMesh R;
         switch (k) {
            case 0: R = bld.union (A, Bc); break;
            case 1: R = bld.intersect (A, Bc); break;
            case 2: R = bld.subtract (A, Bc); break;
            default: R = bld.subtract (Bc, A); break;
         }
         checkStats (bld, name);
         check (Math.abs (volume (R) - expect[k]) <= tol,
                name + ": vol " + volume (R) + ", expected " + expect[k]);
      }
      // both inverted
      String name = label + " I (both inverted)";
      PolygonalMesh R = bld.intersect (Ac, Bc);
      checkStats (bld, name);
      check (Math.abs (volume (R) + volU) <= tol,
             name + ": vol " + volume (R) + ", expected " + (-volU));
   }

   /**
    * Tests inverted closed meshes (inward-facing normals, negative
    * volume), whose inside is the complement of their enclosed region:
    * overlapping, nested (with no intersections) and disjoint pairs.
    */
   void testInvertedMeshes() {
      PolygonalMesh A = box (1, 1, 1, 0, 0, 0);
      PolygonalMesh small = box (0.3, 0.3, 0.3, 0.1, 0, 0);
      PolygonalMesh torus = MeshFactory.createTorus (1.0, 0.3, 24, 12);
      checkInverted (
         "boxes", A, transformed (A, pose (0.3, 0.4, 0.5, 1, 2, 3, 27)));
      checkInverted ("torus/box", torus, box (0.6, 3, 0.4, 1, 0, 0.1));
      checkInverted ("box/torus", box (0.6, 3, 0.4, 1, 0, 0.1), torus);
      checkInverted ("nested", A, small);
      checkInverted ("nested(rev)", small, A);
      checkInverted ("disjoint", A, box (1, 1, 1, 3, 0, 0));
   }

   public void test() {
      testBuilderApi();
      testInvertedMeshes();
      testConstructedPairs();
      testNoneRegions();
      testNoneFlushFaces();
      testKernel();
      testOpenMeshes();
      testDeterminism();
      testSubsetTrees();
      testOutputTopology();
      testRegressionCases();
      if (myNumFailures > 0) {
         for (String s : myFailures) {
            System.out.println ("FAIL: " + s);
         }
         throw new TestException (
            myNumFailures + " failures in " + myNumChecks + " checks");
      }
   }

   public static void main (String[] args) {
      CSGBuilderTest tester = new CSGBuilderTest();
      for (int i=0; i<args.length; i++) {
         if (args[i].equals ("-verbose")) {
            tester.myVerbose = true;
         }
         else if (args[i].equals ("-recon")) {
            tester.myReconTol = Double.parseDouble (args[++i]);
         }
         else if (args[i].equals ("-failFast")) {
            tester.myFailFast = true;
         }
      }
      tester.runtest();
   }
}
