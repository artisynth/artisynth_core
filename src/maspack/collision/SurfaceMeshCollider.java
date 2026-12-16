package maspack.collision;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;

import maspack.geometry.BVFeatureQuery;
import maspack.geometry.Face;
import maspack.geometry.HalfEdge;
import maspack.geometry.MeshBase;
import maspack.geometry.PolygonalMesh;
import maspack.geometry.TriangleIntersector;
import maspack.geometry.Vertex3d;
import maspack.matrix.Point3d;
import maspack.matrix.Vector2d;
import maspack.matrix.Vector3d;
import maspack.collision.SurfaceMeshIntersector.RegionType;

public class SurfaceMeshCollider implements AbstractCollider {

   private static boolean useAjlCollision = false;
   
   /**
    * Enables the default use of AJL collisions.
    */
   public static void setAjlCollision (boolean enable) {
      useAjlCollision = enable;
   }
   
   /**
    * Queries whether AJL collisions are enabled by default.
    */
   public static boolean getAjlCollision() {
      return useAjlCollision;
   }
   
   /*
    * The meshIntersector generates the contours and feature information that
    * describe the mesh intersection.
    */
   public SurfaceMeshIntersector meshIntersector =
      new SurfaceMeshIntersector();

   /*
    * The intersector is used to find the nearest point on an opposing face for
    * each inside vertex.
    */
   private TriangleIntersector faceIntersector = new TriangleIntersector();

   // Facilitates the useAjlCollision flag
   public static AbstractCollider newCollider() {
      if (SurfaceMeshCollider.useAjlCollision) {
         return new SurfaceMeshCollider();
      }
      else {
         return new MeshCollider();
      }
   }

   HashMap<PenetrationRegion,PenetrationRegion> findOpposingRegions(
      ArrayList<PenetrationRegion> regions0, 
      ArrayList<PenetrationRegion> regions1) {
      
      HashSet<PenetrationRegion> unmatched1 = 
         new LinkedHashSet<PenetrationRegion>();
      HashMap<PenetrationRegion,PenetrationRegion> opposingRegions = 
         new LinkedHashMap<PenetrationRegion,PenetrationRegion>();
      unmatched1.addAll (regions1);
      for (PenetrationRegion r0 : regions0) {
         PenetrationRegion found = null;
         for (PenetrationRegion r1 : regions1) {
            if (r0.myContours.equals(r1.myContours)) {
               found = r1;
            }
         }
         if (found != null) {
            opposingRegions.put (r0, found);
            regions1.remove (found);
         }
      }
      return opposingRegions;
   }      
      
   /*
    * Main interface for determining contact information.  ContactInfo
    * populated with the results of the collision analysis. Returns null if
    * there is no collision. mesh0, mesh1 are the candidate colliding surface
    * meshes.
    */
   public ContactInfo getContacts (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {

      ContactInfo cinfo = meshIntersector.findContoursAndRegions (
         mesh0, RegionType.INSIDE, mesh1, RegionType.INSIDE);
      if (cinfo != null && cinfo.numContours() > 0) {
         return cinfo;
      }
      else {
         return null;
      }
   }

   public ArrayList<IntersectionContour> getContours (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      
      ArrayList<IntersectionContour> contours = 
         meshIntersector.findContours (mesh0, mesh1);
      return contours.size() > 0 ? contours : null;
   }
   
   /*
    * For each penetrating vertex, find the closest opposing face and add a
    * corresponding new element to the list of ContactPenetratingPoints
    */
   public static void collideVerticesWithFaces (
      ArrayList<PenetratingPoint> cpps,
      PenetrationRegion region, 
      PolygonalMesh otherMesh) {
      collideVerticesWithFaces (
         cpps, region, otherMesh, VertexContactType.NEAREST_FACE);
   }

   /*
    * For each penetrating vertex, find the opposing face, as determined by
    * contactType, and add a corresponding new element to the list of
    * ContactPenetratingPoints
    */
   public static void collideVerticesWithFaces (
      ArrayList<PenetratingPoint> cpps,
      PenetrationRegion region, 
      PolygonalMesh otherMesh,
      VertexContactType contactType) {
      
      BVFeatureQuery query = new BVFeatureQuery();
      Vector2d uv = new Vector2d();
      Point3d nearPnt = new Point3d();
      Vector3d disp = new Vector3d();
      Point3d wpnt = new Point3d();

      boolean castRays = (contactType == VertexContactType.VERTEX_NORMAL_RAY);
      PenetratingPoint cpp;
      for (Vertex3d vtx : region.myVertices) {
         vtx.getWorldPoint (wpnt);
         cpp = null;
         if (castRays) {
            cpp = castVertexNormalRay (query, vtx, wpnt, otherMesh, region);
         }
         if (cpp == null) {
            Face face = query.nearestFaceToPoint (nearPnt, uv, otherMesh, wpnt);
            disp.sub (nearPnt, wpnt);
            cpp = new PenetratingPoint (vtx, face, uv, nearPnt, disp, region);
            if (castRays) {
               // ray missed; use the face normal as the contact normal
               face.getWorldNormal (cpp.normal);
            }
         }
         cpps.add (cpp);
      }
      if (castRays && correctedRayNormals) {
         recastWithCorrectedNormals (
            cpps, cpps.size()-region.myVertices.size(), otherMesh, query);
      }
   }

   // EXPERIMENTAL: recompute ray normals with penetrating vertices
   // replaced by their first-pass hit points
   public static boolean correctedRayNormals = true;

   static void recastWithCorrectedNormals (
      ArrayList<PenetratingPoint> cpps, int idx0,
      PolygonalMesh otherMesh, BVFeatureQuery query) {

      HashMap<Vertex3d,Point3d> projected = new HashMap<>();
      for (int i=idx0; i<cpps.size(); i++) {
         PenetratingPoint cpp = cpps.get(i);
         projected.put (cpp.vertex, cpp.position);
      }
      Vector3d nrm = new Vector3d();
      Point3d wpnt = new Point3d();
      for (int i=idx0; i<cpps.size(); i++) {
         PenetratingPoint cpp = cpps.get(i);
         Vertex3d vtx = cpp.vertex;
         nrm.setZero();
         java.util.Iterator<HalfEdge> it = vtx.getIncidentHalfEdges();
         while (it.hasNext()) {
            HalfEdge he = it.next();
            nrm.angleWeightedCrossAdd (
               correctedPos (he.getTail(), projected),
               correctedPos (he.getHead(), projected),
               correctedPos (he.getNext().getHead(), projected));
         }
         if (nrm.normSquared() == 0) {
            continue;
         }
         nrm.normalize();
         nrm.negate();
         vtx.getWorldPoint (wpnt);
         PenetratingPoint newCpp = castRay (
            query, vtx, wpnt, nrm, otherMesh, cpp.region);
         if (newCpp != null) {
            cpps.set (i, newCpp);
         }
      }
   }

   private static Point3d correctedPos (
      Vertex3d vtx, HashMap<Vertex3d,Point3d> projected) {
      Point3d pos = projected.get (vtx);
      return pos != null ? pos : vtx.getWorldPoint();
   }

   // maximum number of faces with non-opposing normals that a vertex normal
   // ray can pass through before the cast is considered to have missed
   private static final int MAX_RAY_SKIPS = 4;

   /**
    * Casts a ray from a penetrating vertex along its negative world vertex
    * normal (angle-weighted), and returns a penetrating point for the first
    * face of {@code otherMesh} which is hit at a non-negative distance and
    * whose normal opposes the vertex normal. Faces that do not oppose the
    * vertex normal are passed through. The point's position, face and coords
    * are given by the hit, its normal is set to the negative vertex normal,
    * and its distance to the ray distance.
    *
    * @param query query object used for the ray cast
    * @param vtx penetrating vertex
    * @param wpnt position of {@code vtx} in world coordinates
    * @param otherMesh opposing mesh
    * @param region region associated with the vertex, or {@code null}
    * @return penetrating point, or {@code null} if no acceptable
    * face was found
    */
   static PenetratingPoint castVertexNormalRay (
      BVFeatureQuery query, Vertex3d vtx, Point3d wpnt,
      PolygonalMesh otherMesh, PenetrationRegion region) {

      Vector3d dir = new Vector3d();
      if (!vtx.computeAngleWeightedNormal (dir)) {
         return null;
      }
      MeshBase mesh = vtx.getMesh();
      if (mesh != null) {
         mesh.transformToWorld (dir);
      }
      dir.negate();
      return castRay (query, vtx, wpnt, dir, otherMesh, region);
   }

   static PenetratingPoint castRay (
      BVFeatureQuery query, Vertex3d vtx, Point3d wpnt, Vector3d dir,
      PolygonalMesh otherMesh, PenetrationRegion region) {

      Point3d hitPnt = new Point3d();
      Vector3d duv = new Vector3d();
      Vector3d fnrm = new Vector3d();
      double tol = 1e-10*otherMesh.getRadius();
      double tmin = 0;
      for (int k=0; k<MAX_RAY_SKIPS; k++) {
         Face face = query.nearestFaceAlongLine (
            hitPnt, duv, otherMesh, wpnt, dir, tmin, Double.POSITIVE_INFINITY);
         if (face == null) {
            return null;
         }
         face.getWorldNormal (fnrm);
         if (fnrm.dot (dir) > 0) {
            // face normal opposes the vertex normal; accept
            Vector2d uv = new Vector2d (duv.y, duv.z);
            Vector3d disp = new Vector3d();
            disp.sub (hitPnt, wpnt);
            PenetratingPoint cpp = 
               new PenetratingPoint (vtx, face, uv, hitPnt, disp, region);
            cpp.normal.set (dir);
            cpp.distance = duv.x;
            return cpp;
         }
         tmin = duv.x + tol;
      }
      return null;
   }

   /*
    * Return true if the edge has no penetrating vertices, or if when the edge's
    * penetrating vertices are moved to their nearest opposing point, the edge
    * will still point inside from an opposing face.
    */
   static boolean needsEdgeEdgeCorrection (
      HalfEdge edge, HashMap<Vertex3d,PenetratingPoint> vertexCpps) {
      PenetratingPoint cppTail = vertexCpps.get (edge.getTail());
      PenetratingPoint cppHead = vertexCpps.get (edge.getHead());

      Vector3d tmp = new Vector3d();
      if (cppHead == null && cppTail == null) {
         return true;
      }
      Point3d newTailPosition =
         cppTail == null ? edge.getTail().getWorldPoint() : cppTail.position;
      Point3d newHeadPosition =
         cppHead == null ? edge.getHead().getWorldPoint() : cppHead.position;
      double eps = 0; // don't know if we care about epsilon here
      if (cppTail != null) {
         tmp.sub (newHeadPosition, cppTail.position);
         if (tmp.dot (cppTail.face.getWorldNormal()) < -eps) {
            return true;
         }
      }
      if (cppHead != null) {
         tmp.sub (newTailPosition, cppHead.position);
         if (tmp.dot (cppHead.face.getWorldNormal()) < -eps) {
            return true;
         }
      }
      return false;
   }

   /*
    * Create an edge-edge contact for each unique pair of HalfEdges where - the
    * edges are from opposite regions, - both edges are in need of edge-edge
    * correction - the geometry is suitable (see EdgeEdgeContact.calculate())
    */
   public ArrayList<EdgeEdgeContact> findEdgeEdgeContacts (
      ContactInfo cinfo) {

      /* First scan the contours for interlocking triangles, */
      HashMap<Vertex3d,PenetratingPoint> vertexCpps = 
         new LinkedHashMap<Vertex3d,PenetratingPoint>();
      for (PenetratingPoint cpp : cinfo.getPenetratingPoints(0)) {
         vertexCpps.put (cpp.vertex, cpp);
      }
      for (PenetratingPoint cpp : cinfo.getPenetratingPoints(1)) {
         vertexCpps.put (cpp.vertex, cpp);
      }
      ArrayList<EdgeEdgeContact> contacts = new ArrayList<EdgeEdgeContact>();
      
      HashMap<PenetrationRegion,PenetrationRegion> opposingRegions = 
         cinfo.findMatchingRegions ();

      for (PenetrationRegion r0 : opposingRegions.keySet()) {
         PenetrationRegion r1 = opposingRegions.get(r0);
         for (HalfEdge edge0 : r0.myEdges) {
            if (needsEdgeEdgeCorrection (edge0, vertexCpps)) {
               for (HalfEdge edge1 : r1.myEdges) {
                  if (needsEdgeEdgeCorrection (edge1, vertexCpps)) {
                     EdgeEdgeContact eec = new EdgeEdgeContact ();
                     if (eec.calculate (this, edge0, edge1)) {
                        // Test the geometry to see if it is a valid edge-edge
                        // contact.
                        eec.region = r0;
                        contacts.add (eec);
                     }
                  }
               }
            }
         }        
      }
      return contacts;
   }

   /* Helper class used to find nearest opposing face to a vertex. */
   static class NearestPoint {
      Face face = null;
      Point3d point = new Point3d();
      Vector2d uv = new Vector2d();
      double dist = Double.POSITIVE_INFINITY;
      Vector3d disp = new Vector3d();
   }

   public double getNearestPoint (Point3d nearest, Face f, Point3d p) {
      Point3d p0, p1, p2;
      p0 = f.getVertex (0).getWorldPoint();
      p1 = f.getVertex (1).getWorldPoint();
      p2 = f.getVertex (2).getWorldPoint();
      return faceIntersector.nearestpoint (p0, p1, p2, p, nearest, null);
   }

   public SurfaceMeshCollider() {
   }
}
