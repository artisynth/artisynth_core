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
import maspack.geometry.MeshFactory.FaceType;

/**
 * Tests MeshHoleFiller, and the MeshUtilities.closeHoles and
 * MeshFactory.fillHoles methods that use it.
 */
public class MeshHoleFillerTest extends UnitTest {

   /**
    * Removes the faces of a mesh whose centroids lie within a distance r of
    * a point, and any vertices left disconnected. Returns the number of
    * faces removed.
    */
   int removeFacesNear (PolygonalMesh mesh, Point3d p, double r) {
      ArrayList<Face> remove = new ArrayList<>();
      Point3d c = new Point3d();
      for (Face f : mesh.getFaces()) {
         f.computeCentroid (c);
         if (c.distance (p) < r) {
            remove.add (f);
         }
      }
      mesh.removeFaces (remove);
      mesh.removeDisconnectedVertices();
      return remove.size();
   }

   /**
    * Checks that a mesh is closed and manifold, with a volume that differs
    * from vol by at most a relative tolerance.
    */
   void checkClosed (
      String name, PolygonalMesh mesh, double vol, double rtol) {
      if (!mesh.isClosed()) {
         throw new TestException (name+": mesh not closed");
      }
      if (!mesh.isManifold()) {
         throw new TestException (name+": mesh not manifold");
      }
      double v = mesh.computeVolume();
      if (Math.abs (v-vol) > rtol*Math.abs(vol)) {
         throw new TestException (
            name+": volume "+v+", expected "+vol+" to within "+rtol);
      }
   }

   /**
    * Checks the counts of a hole filler.
    */
   void checkCounts (
      String name, MeshHoleFiller filler,
      int nfilled, int nfailed, int nfallbacks) {
      if (filler.numFilled() != nfilled ||
          filler.numFailed() != nfailed ||
          filler.numFallbacks() != nfallbacks) {
         throw new TestException (
            name+": filled/failed/fallbacks "+filler.numFilled()+"/"+
            filler.numFailed()+"/"+filler.numFallbacks()+", expected "+
            nfilled+"/"+nfailed+"/"+nfallbacks);
      }
   }

   /**
    * Holes in a sphere, which are not planar.
    */
   public void testSphere() {
      PolygonalMesh mesh = MeshFactory.createIcosahedralSphere (1.0, 4);
      double vol = mesh.computeVolume();
      int nf = mesh.numFaces();
      removeFacesNear (mesh, new Point3d (0, 0, 1), 0.4);
      removeFacesNear (mesh, new Point3d (1, 0, 0), 0.2);
      int nbnd = numBoundaryEdges (mesh);
      MeshHoleFiller filler = new MeshHoleFiller();
      filler.fillHoles (mesh);
      checkCounts ("sphere", filler, 2, 0, 0);
      // each hole of n edges is filled with n-2 triangles
      if (filler.getAddedFaces().size() != nbnd - 4) {
         throw new TestException (
            "sphere: added "+filler.getAddedFaces().size()+
            " faces, expected "+(nbnd-4));
      }
      checkClosed ("sphere", mesh, vol, 0.02);
      if (mesh.numFaces() > nf) {
         throw new TestException ("sphere: more faces than original");
      }
   }

   /**
    * A hole on the inside of a torus, where the surface is saddle-shaped.
    */
   public void testTorus() {
      PolygonalMesh mesh = MeshFactory.createTorus (2.0, 1.0, 48, 24);
      double vol = mesh.computeVolume();
      removeFacesNear (mesh, new Point3d (1, 0, 0), 0.6);
      MeshHoleFiller filler = new MeshHoleFiller();
      filler.fillHoles (mesh);
      checkCounts ("torus", filler, 1, 0, 0);
      checkClosed ("torus", mesh, vol, 0.02);
   }

   /**
    * Holes of different sizes, with a maximum hole size.
    */
   public void testMaxHoleSize() {
      PolygonalMesh mesh = MeshFactory.createIcosahedralSphere (1.0, 4);
      removeFacesNear (mesh, new Point3d (0, 0, 1), 0.4);
      removeFacesNear (mesh, new Point3d (1, 0, 0), 0.2);
      ArrayList<ArrayList<HalfEdge>> loops =
         MeshHoleFiller.findBoundaryLoops (mesh);
      if (loops.size() != 2) {
         throw new TestException (
            "maxHoleSize: "+loops.size()+" loops, expected 2");
      }
      int nsmall = Math.min (loops.get(0).size(), loops.get(1).size());
      int nlarge = Math.max (loops.get(0).size(), loops.get(1).size());
      if (nsmall == nlarge) {
         throw new TestException ("maxHoleSize: holes have the same size");
      }
      MeshHoleFiller filler = new MeshHoleFiller();
      filler.setMaxHoleSize (nsmall);
      filler.fillHoles (mesh);
      checkCounts ("maxHoleSize", filler, 1, 0, 0);
      loops = MeshHoleFiller.findBoundaryLoops (mesh);
      if (loops.size() != 1 || loops.get(0).size() != nlarge) {
         throw new TestException (
            "maxHoleSize: large hole not left open");
      }
   }

   /**
    * An open box, whose planar hole is filled by the planar fallback
    * when the DP size limit is exceeded, and by DP otherwise.
    */
   public void testOpenBox() {
      for (int dpsize : new int[] { 3, 500 }) {
         PolygonalMesh mesh = MeshFactory.createBox (
            2.0, 1.0, 1.0, Point3d.ZERO, 8, 4, 4,
            /*addNormals=*/false, FaceType.TRI);
         double vol = mesh.computeVolume();
         ArrayList<Face> top = new ArrayList<>();
         for (Face f : mesh.getFaces()) {
            Vector3d nrm = f.getNormal();
            if (nrm.z > 0.99) {
               top.add (f);
            }
         }
         mesh.removeFaces (top);
         mesh.removeDisconnectedVertices();
         MeshHoleFiller filler = new MeshHoleFiller();
         filler.setMaxDPSize (dpsize);
         filler.fillHoles (mesh);
         String name = "openBox (dpsize "+dpsize+")";
         checkCounts (name, filler, 1, 0, dpsize == 3 ? 1 : 0);
         checkClosed (name, mesh, vol, 1e-10);
      }
   }

   /**
    * Two holes that touch at a vertex, forming a boundary that passes
    * through that vertex twice.
    */
   public void testPinchedHole() {
      PolygonalMesh mesh = MeshFactory.createIcosahedralSphere (1.0, 3);
      double vol = mesh.computeVolume();
      // remove two faces that share only a vertex
      Vertex3d vtx = mesh.getVertex (0);
      ArrayList<Face> faces = new ArrayList<>();
      Iterator<HalfEdge> it = vtx.getIncidentHalfEdges();
      while (it.hasNext()) {
         faces.add (it.next().getFace());
      }
      Face f0 = faces.get(0);
      Face f1 = null;
      for (Face f : faces) {
         if (f != f0 && !sharesEdge (f, f0)) {
            f1 = f;
            break;
         }
      }
      mesh.removeFaces (Arrays.asList (f0, f1));
      ArrayList<ArrayList<HalfEdge>> loops =
         MeshHoleFiller.findBoundaryLoops (mesh);
      if (loops.size() != 2) {
         throw new TestException (
            "pinched hole: "+loops.size()+" loops, expected 2");
      }
      MeshHoleFiller filler = new MeshHoleFiller();
      filler.fillHoles (mesh);
      checkCounts ("pinched hole", filler, 2, 0, 0);
      checkClosed ("pinched hole", mesh, vol, 1e-10);
   }

   /**
    * The wrapper methods in MeshUtilities and MeshFactory.
    */
   public void testWrappers() {
      PolygonalMesh mesh = MeshFactory.createIcosahedralSphere (1.0, 4);
      double vol = mesh.computeVolume();
      removeFacesNear (mesh, new Point3d (0, 0, 1), 0.4);
      removeFacesNear (mesh, new Point3d (1, 0, 0), 0.2);
      PolygonalMesh copy = mesh.copy();
      MeshUtilities.closeHoles (mesh, 0);
      checkClosed ("closeHoles", mesh, vol, 0.02);
      if (!MeshFactory.fillHoles (copy)) {
         throw new TestException ("fillHoles: returned false");
      }
      checkClosed ("fillHoles", copy, vol, 0.02);
   }

   private boolean sharesEdge (Face f, Face g) {
      HalfEdge he = f.firstHalfEdge();
      do {
         if (he.opposite != null && he.opposite.getFace() == g) {
            return true;
         }
         he = he.getNext();
      } while (he != f.firstHalfEdge());
      return false;
   }

   private int numBoundaryEdges (PolygonalMesh mesh) {
      int num = 0;
      for (Face f : mesh.getFaces()) {
         HalfEdge he = f.firstHalfEdge();
         do {
            if (he.opposite == null) {
               num++;
            }
            he = he.getNext();
         } while (he != f.firstHalfEdge());
      }
      return num;
   }

   public void test() {
      testSphere();
      testTorus();
      testMaxHoleSize();
      testOpenBox();
      testPinchedHole();
      testWrappers();
   }

   public static void main (String[] args) {
      RandomGenerator.setSeed (0x1234);
      MeshHoleFillerTest tester = new MeshHoleFillerTest();
      tester.runtest();
   }
}
