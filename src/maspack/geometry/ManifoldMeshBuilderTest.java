/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.ArrayList;

import maspack.matrix.Point3d;
import maspack.util.UnitTest;

/**
 * Tests ManifoldMeshBuilder.
 */
public class ManifoldMeshBuilderTest extends UnitTest {

   // outward-oriented faces of a tetrahedron with vertices v0..v0+3
   static void addTet (ArrayList<int[]> tris, int v0) {
      tris.add (new int[] { v0, v0+2, v0+1 });
      tris.add (new int[] { v0, v0+1, v0+3 });
      tris.add (new int[] { v0, v0+3, v0+2 });
      tris.add (new int[] { v0+1, v0+2, v0+3 });
   }

   static Point3d[] tetPositions (double x, double y, double z) {
      return new Point3d[] {
         new Point3d (x, y, z), new Point3d (x+1, y, z),
         new Point3d (x, y+1, z), new Point3d (x, y, z+1) };
   }

   static Point3d[] concat (Point3d[]... arrays) {
      ArrayList<Point3d> list = new ArrayList<>();
      for (Point3d[] a : arrays) {
         for (Point3d p : a) {
            list.add (p);
         }
      }
      return list.toArray (new Point3d[0]);
   }

   void checkTopology (
      String msg, ManifoldMeshBuilder builder, PolygonalMesh mesh,
      boolean manifold, boolean closed) {
      checkEquals (msg+" manifold", builder.isManifold(), manifold);
      checkEquals (msg+" closed", builder.isClosed(), closed);
      checkEquals (msg+" mesh manifold", mesh.isManifold(), manifold);
      checkEquals (msg+" mesh closed", mesh.isClosed(), closed);
   }

   void testTet() {
      Point3d[] pos = tetPositions (0, 0, 0);
      ArrayList<int[]> tris = new ArrayList<>();
      addTet (tris, 0);
      ManifoldMeshBuilder builder = new ManifoldMeshBuilder();
      PolygonalMesh mesh = builder.build (pos, tris);
      checkEquals ("tet faces", mesh.numFaces(), 4);
      checkEquals ("tet vertices", mesh.numVertices(), 4);
      checkEquals ("tet known", builder.isTopologyKnown(), true);
      checkEquals ("tet split", builder.numSplitVertices(), 0);
      checkTopology ("tet", builder, mesh, true, true);
      // positions used by reference (vertices are numbered by first use)
      for (int i=0; i<4; i++) {
         Point3d p = mesh.getVertex(i).pnt;
         boolean found = false;
         for (Point3d q : pos) {
            found |= (p == q);
         }
         checkEquals ("tet by reference "+i, found, true);
      }
      checkEquals ("tet volume", Math.abs(mesh.computeVolume()-1/6.0) < 1e-14,
                   true);
   }

   void testPinched() {
      // two tets sharing vertex 0, with the second tet reflected through it
      Point3d[] pos = concat (
         tetPositions (0, 0, 0),
         new Point3d[] {
            new Point3d (-1, 0, 0), new Point3d (0, -1, 0),
            new Point3d (0, 0, -1) });
      ArrayList<int[]> tris = new ArrayList<>();
      addTet (tris, 0);
      // reflected tet (0,4,5,6): reflection reverses orientation
      tris.add (new int[] { 0, 4, 5 });
      tris.add (new int[] { 0, 6, 4 });
      tris.add (new int[] { 0, 5, 6 });
      tris.add (new int[] { 4, 6, 5 });
      ManifoldMeshBuilder builder = new ManifoldMeshBuilder();
      PolygonalMesh mesh = builder.build (pos, tris);
      checkEquals ("pinched split", builder.numSplitVertices(), 1);
      checkEquals ("pinched vertices", mesh.numVertices(), 8);
      checkTopology ("pinched", builder, mesh, true, true);
      checkEquals (
         "pinched volume", Math.abs(mesh.computeVolume()-1/3.0) < 1e-14, true);

      // without topology repair, the vertex is not split
      tris.clear();
      addTet (tris, 0);
      tris.add (new int[] { 0, 4, 5 });
      tris.add (new int[] { 0, 6, 4 });
      tris.add (new int[] { 0, 5, 6 });
      tris.add (new int[] { 4, 6, 5 });
      builder.setRepairTopology (false);
      mesh = builder.build (pos, tris);
      checkEquals ("pinched norepair known", builder.isTopologyKnown(), false);
      checkEquals ("pinched norepair unpaired", builder.numUnpairedEdges(), -1);
      checkEquals ("pinched norepair vertices", mesh.numVertices(), 7);
      checkEquals ("pinched norepair manifold", builder.isManifold(), false);
   }

   void testOpposedAndOpen() {
      // tet plus a separate flat two-sided triangle, which is removed
      Point3d[] pos = concat (
         tetPositions (0, 0, 0),
         new Point3d[] {
            new Point3d (3, 0, 0), new Point3d (4, 0, 0),
            new Point3d (3, 1, 0) });
      ArrayList<int[]> tris = new ArrayList<>();
      addTet (tris, 0);
      tris.add (new int[] { 4, 5, 6 });
      tris.add (new int[] { 4, 6, 5 });
      ManifoldMeshBuilder builder = new ManifoldMeshBuilder();
      PolygonalMesh mesh = builder.build (pos, tris);
      checkEquals ("opposed faces", mesh.numFaces(), 4);
      checkEquals ("opposed vertices", mesh.numVertices(), 4);
      checkEquals ("opposed unused", builder.numUnusedVertices(), 0);
      checkTopology ("opposed", builder, mesh, true, true);

      // open tet
      pos = tetPositions (0, 0, 0);
      tris.clear();
      addTet (tris, 0);
      tris.remove (3);
      mesh = builder.build (pos, tris);
      checkEquals ("open unpaired", builder.numUnpairedEdges(), 3);
      checkEquals ("open duplicate", builder.numDuplicateEdges(), 0);
      checkTopology ("open", builder, mesh, true, false);
   }

   void testSphere() {
      PolygonalMesh sphere = MeshFactory.createIcosahedralSphere (1.0, 3);
      Point3d[] pos = new Point3d[sphere.numVertices()];
      for (int i=0; i<pos.length; i++) {
         pos[i] = new Point3d (sphere.getVertex(i).pnt);
      }
      ArrayList<int[]> tris = new ArrayList<>();
      for (Face f : sphere.getFaces()) {
         tris.add (f.getVertexIndices());
      }
      ArrayList<int[]> copy = new ArrayList<>();
      for (int[] tri : tris) {
         copy.add (tri.clone());
      }
      PolygonalMesh mesh = MeshUtilities.buildManifoldMesh (pos, tris);
      checkEquals ("sphere faces", mesh.numFaces(), sphere.numFaces());
      checkEquals ("sphere closed", mesh.isClosed(), true);
      for (int i=0; i<tris.size(); i++) {
         checkEquals ("sphere tris unmodified "+i,
                      java.util.Arrays.equals (tris.get(i), copy.get(i)),
                      true);
      }
      // with reconditioning
      ManifoldMeshBuilder builder = new ManifoldMeshBuilder();
      builder.setReconditionTol (1e-7);
      mesh = builder.build (pos, copy);
      checkEquals ("sphere recon faces", mesh.numFaces(), sphere.numFaces());
      checkTopology ("sphere recon", builder, mesh, true, true);
   }

   public void test() {
      testTet();
      testPinched();
      testOpposedAndOpen();
      testSphere();
   }

   public static void main (String[] args) {
      ManifoldMeshBuilderTest tester = new ManifoldMeshBuilderTest();
      tester.runtest();
   }
}
