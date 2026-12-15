/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import maspack.util.UnitTest;
import maspack.util.TestException;

/**
 * Tests PolygonalMeshCheck.
 */
public class PolygonalMeshCheckTest extends UnitTest {

   PolygonalMeshCheck myCheck = new PolygonalMeshCheck();

   /**
    * Checks mesh, with self-intersections, and verifies the number of each
    * kind of defect. An expected number < 0 is not checked.
    */
   void check (
      String msg, PolygonalMesh mesh, int nopen, int nmedges, int nmverts,
      int nisolated, int nzfaces, int nzedges, int nselfix) {
      myCheck.check (mesh, /*selfIntersections=*/true);
      int[] chk = new int[] {
         myCheck.getOpenEdges().size(),
         myCheck.getNonManifoldEdges().size(),
         myCheck.getNonManifoldVertices().size(),
         myCheck.getIsolatedVertices().size(),
         myCheck.getZeroAreaFaces().size(),
         myCheck.getZeroLengthEdges().size(),
         myCheck.getSelfIntersections().size() };
      int[] exp = new int[] {
         nopen, nmedges, nmverts, nisolated, nzfaces, nzedges, nselfix };
      for (int i=0; i<chk.length; i++) {
         if (exp[i] >= 0 && chk[i] != exp[i]) {
            myCheck.printSummary (System.out);
            throw new TestException (
               msg + ": defect counts " + toStr(chk) +
               ", expected " + toStr(exp));
         }
      }
      // consistency with PolygonalMesh topology predicates
      checkEquals (msg+": isClosed", mesh.isClosed(), myCheck.isClosed());
      checkEquals (msg+": isManifold", mesh.isManifold(), myCheck.isManifold());
   }

   String toStr (int[] vals) {
      StringBuilder sb = new StringBuilder();
      for (int v : vals) {
         sb.append (" " + v);
      }
      return sb.toString();
   }

   PolygonalMesh createTriBox (double x, double y, double z) {
      PolygonalMesh box = MeshFactory.createBox (1.0, 1.0, 1.0, x, y, z);
      box.triangulate();
      return box;
   }

   public void test() {
      // closed meshes
      PolygonalMesh mesh = createTriBox (0, 0, 0);
      check ("box", mesh, 0, 0, 0, 0, 0, 0, 0);
      checkEquals ("box valid", myCheck.isValid(), true);
      check ("quadTorus", MeshFactory.createQuadTorus (1.0, 0.3, 32, 16),
             0, 0, 0, 0, 0, 0, 0);
      check ("sphere", MeshFactory.createIcosahedralSphere (1.0, 2),
             0, 0, 0, 0, 0, 0, 0);
      check ("torus", MeshFactory.createTorus (1.0, 0.3, 32, 16),
             0, 0, 0, 0, 0, 0, 0);

      // open box: one triangle removed, giving 3 open edges
      mesh = createTriBox (0, 0, 0);
      mesh.removeFace (mesh.getFace(0));
      check ("openBox", mesh, 3, 0, 0, 0, 0, 0, 0);
      // open quad torus: one quad removed, giving 4 open edges
      mesh = MeshFactory.createQuadTorus (1.0, 0.3, 32, 16);
      mesh.removeFace (mesh.getFace(0));
      check ("openQuadTorus", mesh, 4, 0, 0, 0, 0, 0, 0);
      checkEquals ("openBox watertight", myCheck.isWatertight(), false);

      // isolated vertex
      mesh = createTriBox (0, 0, 0);
      mesh.addVertex (5, 5, 5);
      check ("isolated", mesh, 0, 0, 0, 1, 0, 0, 0);

      // two boxes sharing a single vertex: non-manifold vertex, but still
      // watertight
      mesh = createTriBox (0, 0, 0);
      PolygonalMesh box1 = createTriBox (1, 1, 1);
      int nv0 = mesh.numVertices();
      Vertex3d shared = null;
      for (Vertex3d v : mesh.getVertices()) {
         if (v.getPosition().distance (
                new maspack.matrix.Point3d(0.5,0.5,0.5)) == 0) {
            shared = v;
         }
      }
      Vertex3d[] vmap = new Vertex3d[box1.numVertices()];
      for (Vertex3d v : box1.getVertices()) {
         if (v.getPosition().distance (shared.getPosition()) == 0) {
            vmap[v.getIndex()] = shared;
         }
         else {
            vmap[v.getIndex()] = mesh.addVertex (v.getPosition());
         }
      }
      for (Face f : box1.getFaces()) {
         mesh.addFace (
            vmap[f.getVertex(0).getIndex()],
            vmap[f.getVertex(1).getIndex()],
            vmap[f.getVertex(2).getIndex()]);
      }
      check ("pinchedBoxes", mesh, 0, 0, 1, 0, 0, 0, 0);
      checkEquals ("pinchedBoxes watertight", myCheck.isWatertight(), true);

      // three triangles sharing an edge
      mesh = new PolygonalMesh();
      mesh.addVertex (0, 0, 0);
      mesh.addVertex (1, 0, 0);
      mesh.addVertex (0, 1, 0);
      mesh.addVertex (0, -1, 0);
      mesh.addVertex (0, 0, 1);
      mesh.addFace (0, 1, 2);
      mesh.addFace (1, 0, 3);
      mesh.addFace (0, 1, 4);
      check ("finEdge", mesh, -1, 1, 2, 0, 0, 0, 0);

      // zero-area face (collinear vertices) and zero-length edge
      mesh = new PolygonalMesh();
      mesh.addVertex (0, 0, 0);
      mesh.addVertex (1, 0, 0);
      mesh.addVertex (2, 0, 0);
      mesh.addVertex (1, 1, 0);
      mesh.addVertex (1, 1, 0);
      mesh.addFace (0, 1, 2);
      mesh.addFace (0, 3, 4);
      check ("zeroFace", mesh, 6, 0, 1, 0, 2, 1, 0);

      // two overlapping boxes combined into one mesh
      mesh = createTriBox (0, 0, 0);
      mesh.addMesh (createTriBox (0.5, 0.3, 0.2));
      myCheck.check (mesh, true);
      checkEquals ("overlapping boxes closed", myCheck.isClosed(), true);
      if (myCheck.getSelfIntersections().size() == 0) {
         throw new TestException ("overlapping boxes: no self-intersections");
      }
      // separate boxes do not intersect
      mesh = createTriBox (0, 0, 0);
      mesh.addMesh (createTriBox (1.5, 0, 0));
      check ("separate boxes", mesh, 0, 0, 0, 0, 0, 0, 0);

      // boxes touching along a face: the coplanar touching faces overlap
      // with non-zero area, and so are counted as intersecting
      mesh = createTriBox (0, 0, 0);
      mesh.addMesh (createTriBox (1.0, 0.0, 0.0));
      myCheck.check (mesh, true);
      if (myCheck.getSelfIntersections().size() == 0) {
         throw new TestException ("touching boxes: no self-intersections");
      }

      // coplanar triangles sharing an edge, folded over
      mesh = new PolygonalMesh();
      mesh.addVertex (0, 0, 0);
      mesh.addVertex (1, 0, 0);
      mesh.addVertex (0, 1, 0);
      mesh.addVertex (0.5, 0.5, 0);
      mesh.addFace (0, 1, 2);
      mesh.addFace (1, 0, 3);
      check ("fold", mesh, 4, 0, 0, 0, 0, 0, 1);

      // coplanar triangles sharing an edge, not folded
      mesh.getVertex(3).setPosition (new maspack.matrix.Point3d (0.5,-0.5,0));
      mesh.notifyVertexPositionsModified();
      check ("noFold", mesh, 4, 0, 0, 0, 0, 0, 0);

      // triangles sharing a vertex, one passing through the other
      mesh = new PolygonalMesh();
      mesh.addVertex (0, 0, 0);
      mesh.addVertex (2, -1, 0);
      mesh.addVertex (2, 1, 0);
      mesh.addVertex (1, 0, -1);
      mesh.addVertex (1, 0, 1);
      mesh.addFace (0, 1, 2);
      mesh.addFace (0, 3, 4);
      check ("vertexPierce", mesh, 6, 0, 1, 0, 0, 0, 1);

      // triangles sharing a vertex, meeting only there
      mesh.getVertex(3).setPosition (new maspack.matrix.Point3d (-1,0,-1));
      mesh.getVertex(4).setPosition (new maspack.matrix.Point3d (-1,0,1));
      mesh.notifyVertexPositionsModified();
      check ("vertexTouch", mesh, 6, 0, 1, 0, 0, 0, 0);

      // disjoint triangles, one piercing the other
      mesh = new PolygonalMesh();
      mesh.addVertex (0, 0, 0);
      mesh.addVertex (2, -1, 0);
      mesh.addVertex (2, 1, 0);
      mesh.addVertex (1, 0, -1);
      mesh.addVertex (1, 0.2, 1);
      mesh.addVertex (1.5, 0, 1);
      mesh.addFace (0, 1, 2);
      mesh.addFace (3, 4, 5);
      check ("pierce", mesh, 6, 0, 0, 0, 0, 0, 1);

      // same, moved apart
      for (int i=3; i<6; i++) {
         mesh.getVertex(i).getPosition().z += 2;
      }
      mesh.notifyVertexPositionsModified();
      check ("noPierce", mesh, 6, 0, 0, 0, 0, 0, 0);

      // sheets: a box, plus a separate two-sided square
      mesh = createTriBox (0, 0, 0);
      myCheck.checkSheets (mesh);
      checkEquals ("box sheets", myCheck.getSheetFaces().size(), 0);
      checkEquals ("box sheets valid", myCheck.isValid(), true);
      int nb = mesh.numVertices();
      mesh.addVertex (2, 0, 0);
      mesh.addVertex (3, 0, 0);
      mesh.addVertex (3, 1, 0);
      mesh.addVertex (2, 1, 0);
      mesh.addFace (nb, nb+1, nb+2);
      mesh.addFace (nb, nb+2, nb+3);
      mesh.addFace (nb, nb+2, nb+1);
      mesh.addFace (nb, nb+3, nb+2);
      myCheck.checkSheets (mesh);
      checkEquals ("sheets", myCheck.getSheetFaces().size(), 4);
      checkEquals ("sheets valid", myCheck.isValid(), false);
      // same, with a non-identity mesh-to-world transform
      maspack.matrix.RigidTransform3d TMW =
         new maspack.matrix.RigidTransform3d (10, -5, 3, 0.3, 0.7, -0.4);
      mesh.setMeshToWorld (TMW);
      myCheck.checkSheets (mesh);
      checkEquals ("sheets moved", myCheck.getSheetFaces().size(), 4);
   }

   public static void main (String[] args) {
      PolygonalMeshCheckTest tester = new PolygonalMeshCheckTest();
      tester.runtest();
   }
}
