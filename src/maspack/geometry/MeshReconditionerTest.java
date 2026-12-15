/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.ArrayList;

import maspack.matrix.Point3d;
import maspack.matrix.Vector3d;
import maspack.util.TestException;
import maspack.util.UnitTest;

/**
 * Tests MeshReconditioner.
 */
public class MeshReconditionerTest extends UnitTest {

   static double minAltitude (PolygonalMesh mesh) {
      double minAlt = Double.POSITIVE_INFINITY;
      Vector3d u = new Vector3d();
      Vector3d v = new Vector3d();
      Vector3d n = new Vector3d();
      for (Face f : mesh.getFaces()) {
         Point3d p0 = f.getVertex(0).getPosition();
         Point3d p1 = f.getVertex(1).getPosition();
         Point3d p2 = f.getVertex(2).getPosition();
         u.sub (p1, p0);
         v.sub (p2, p0);
         n.cross (u, v);
         double lmax = Math.max (
            p0.distance(p1), Math.max (p1.distance(p2), p2.distance(p0)));
         minAlt = Math.min (minAlt, lmax == 0 ? 0 : n.norm()/lmax);
      }
      return minAlt;
   }

   /**
    * Reconditions a mesh and checks that the result is closed and manifold,
    * has no ill-conditioned triangles, and has the expected volume.
    */
   void checkRecondition (
      String name, PolygonalMesh mesh, double tol, int expectedPinches) {

      double vol0 = mesh.computeVolume();
      if (minAltitude (mesh) >= tol) {
         throw new TestException (
            name+": test mesh has no ill-conditioned triangles");
      }
      MeshReconditioner recon = new MeshReconditioner (tol);
      int nops = recon.recondition (mesh);
      if (nops == 0) {
         throw new TestException (name+": no operations performed");
      }
      if (recon.numRemainingBad() != 0) {
         throw new TestException (
            name+": "+recon.numRemainingBad()+" ill-conditioned triangles remain");
      }
      if (expectedPinches >= 0 && recon.numPinches() != expectedPinches) {
         throw new TestException (
            name+": expected "+expectedPinches+" pinches, got "+
            recon.numPinches());
      }
      if (minAltitude (mesh) < tol) {
         throw new TestException (
            name+": min altitude "+minAltitude(mesh)+" less than "+tol);
      }
      if (!mesh.isClosed() || !mesh.isManifold()) {
         throw new TestException (
            name+": result not closed and manifold");
      }
      // all changes are in flat regions, so the volume should not change
      double vol = mesh.computeVolume();
      if (Math.abs (vol-vol0) > 1e-14*Math.abs(vol0)) {
         throw new TestException (
            name+": volume changed from "+vol0+" to "+vol);
      }
   }

   /**
    * Finds a vertex in the interior of the top face of a box centered at the
    * origin.
    */
   Vertex3d findTopInteriorVertex (PolygonalMesh box, double w) {
      for (Vertex3d vtx : box.getVertices()) {
         Point3d p = vtx.getPosition();
         if (Math.abs (p.z-w/2) < 1e-12 &&
             Math.abs (p.x) < w/2-1e-8 && Math.abs (p.y) < w/2-1e-8) {
            return vtx;
         }
      }
      return null;
   }

   /**
    * Creates needles by moving an interior vertex of a flat face very close
    * to one of its neighbors.
    */
   void testNeedle (double eps) {
      double w = 1.0;
      PolygonalMesh box = MeshFactory.createBox (
         w, w, w, Point3d.ZERO, 4, 4, 4);
      Vertex3d vtx = findTopInteriorVertex (box, w);
      Vertex3d nbr = vtx.firstIncidentHalfEdge().tail;
      Point3d p = new Point3d();
      p.interpolate (nbr.getPosition(), eps, vtx.getPosition());
      vtx.setPosition (p);
      box.notifyVertexPositionsModified();
      checkRecondition ("needle", box, 1e-6, 0);
   }

   /**
    * Creates caps by moving an interior vertex of a flat face very close to
    * the opposite edge of one of its triangles.
    */
   void testCap (double eps) {
      double w = 1.0;
      PolygonalMesh box = MeshFactory.createBox (
         w, w, w, Point3d.ZERO, 4, 4, 4);
      Vertex3d vtx = findTopInteriorVertex (box, w);
      HalfEdge he = vtx.firstIncidentHalfEdge();
      // edge opposite vtx in the face of he
      Point3d mid = new Point3d();
      mid.add (he.next.head.getPosition(), he.tail.getPosition());
      mid.scale (0.5);
      Point3d p = new Point3d();
      p.interpolate (mid, eps, vtx.getPosition());
      vtx.setPosition (p);
      box.notifyVertexPositionsModified();
      checkRecondition ("cap", box, 1e-6, 0);
   }

   /**
    * Creates a T-junction on a sharp edge of a cube, patched with two
    * zero-area back-to-back caps, as can be produced by CSG operations.
    */
   void testPinch() {
      PolygonalMesh cube = MeshFactory.createBox (1, 1, 1);
      ArrayList<Point3d> pnts = new ArrayList<>();
      for (Vertex3d vtx : cube.getVertices()) {
         pnts.add (new Point3d (vtx.getPosition()));
      }
      ArrayList<int[]> faces = new ArrayList<>();
      for (Face f : cube.getFaces()) {
         faces.add (f.getVertexIndices());
      }
      // find a face T1 = (a,b,c) and the face T2 = (b,a,d) on the other side
      // of (a,b), such that (a,b) is a sharp edge
      int i1 = -1, i2 = -1, k1 = -1;
      Vector3d n1 = new Vector3d();
      Vector3d n2 = new Vector3d();
      search:
      for (int fi=0; fi<faces.size(); fi++) {
         for (int k=0; k<3; k++) {
            int a = faces.get(fi)[k];
            int b = faces.get(fi)[(k+1)%3];
            for (int fj=0; fj<faces.size(); fj++) {
               int[] fc = faces.get(fj);
               for (int kk=0; kk<3; kk++) {
                  if (fc[kk] == b && fc[(kk+1)%3] == a) {
                     cube.getFace(fi).computeNormal (n1);
                     cube.getFace(fj).computeNormal (n2);
                     if (n1.dot (n2) < 0.5) {
                        i1 = fi; i2 = fj; k1 = k;
                        break search;
                     }
                  }
               }
            }
         }
      }
      if (i1 == -1) {
         throw new TestException ("pinch: sharp edge not found");
      }
      int[] f1 = faces.get(i1);
      int[] f2 = faces.get(i2);
      int a = f1[k1];
      int b = f1[(k1+1)%3];
      int c = f1[(k1+2)%3];
      int d = -1;
      for (int v : f2) {
         if (v != a && v != b) {
            d = v;
         }
      }
      // coincident vertices P and Q at the midpoint of (a,b)
      Point3d mid = new Point3d();
      mid.add (pnts.get(a), pnts.get(b));
      mid.scale (0.5);
      int P = pnts.size();
      pnts.add (new Point3d (mid));
      int Q = pnts.size();
      pnts.add (new Point3d (mid));
      faces.set (i1, new int[] { a, P, c });
      faces.set (i2, new int[] { b, Q, d });
      faces.add (new int[] { P, b, c });
      faces.add (new int[] { Q, a, d });
      faces.add (new int[] { P, a, b }); // zero-area caps
      faces.add (new int[] { Q, b, a });

      PolygonalMesh mesh = new PolygonalMesh();
      mesh.set (pnts.toArray (new Point3d[0]), faces.toArray (new int[0][]));
      if (!mesh.isClosed() || !mesh.isManifold()) {
         throw new TestException ("pinch: test mesh not closed and manifold");
      }
      int nv = mesh.numVertices();
      checkRecondition ("pinch", mesh, 1e-6, 1);
      if (mesh.numVertices() != nv-1) {
         throw new TestException (
            "pinch: expected "+(nv-1)+" vertices, got "+mesh.numVertices());
      }
   }

   /**
    * Checks that a well-conditioned mesh is left unchanged.
    */
   void testNoChange() {
      PolygonalMesh mesh = MeshFactory.createIcosahedralSphere (1.0, 2);
      int nv = mesh.numVertices();
      int nf = mesh.numFaces();
      int nops = MeshReconditioner.recondition (mesh, 1e-6);
      if (nops != 0 || mesh.numVertices() != nv || mesh.numFaces() != nf) {
         throw new TestException ("noChange: mesh was modified");
      }
   }

   public void test() {
      testNoChange();
      testNeedle (1e-9);
      testNeedle (0);
      testCap (1e-9);
      testCap (0);
      testPinch();
   }

   public static void main (String[] args) {
      MeshReconditionerTest tester = new MeshReconditionerTest();
      tester.runtest();
   }
}
