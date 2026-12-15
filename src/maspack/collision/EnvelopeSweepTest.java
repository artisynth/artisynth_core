/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Random;

import maspack.geometry.Face;
import maspack.geometry.MeshFactory;
import maspack.geometry.Vertex3d;
import maspack.geometry.PolygonalMesh;
import maspack.matrix.Point2d;
import maspack.matrix.Point3d;
import maspack.geometry.RobustPreds;
import maspack.matrix.Vector3d;
import maspack.util.TestException;
import maspack.util.UnitTest;

/**
 * Tests for EnvelopeSweep.
 */
public class EnvelopeSweepTest extends UnitTest {

   boolean verbose = false;
   Random myRand = new Random (0x2d5);

   /**
    * Returns u perturbed by amp*rand(-1,1) in x and y, then normalized.
    */
   Vector3d perturb (Vector3d u, double amp) {
      Vector3d up = new Vector3d (u);
      up.normalize();
      up.x += amp*(2*myRand.nextDouble()-1);
      up.y += amp*(2*myRand.nextDouble()-1);
      up.normalize();
      return up;
   }

   /**
    * Checks the invariants of an EnvelopeSweep for mesh B and direction u.
    */
   EnvelopeSweep checkClassification (
      String name, PolygonalMesh meshB, Vector3d u) {
      return checkClassification (name, meshB, u, 0);
   }

   EnvelopeSweep checkClassification (
      String name, PolygonalMesh meshB, Vector3d u, double minCos) {

      EnvelopeSweep env = new EnvelopeSweep (meshB, u, minCos);
      int nf = env.getTriangles().length;
      checkEquals (name+": face count",
                   env.numFrontFaces()+env.numBackFaces()+
                   env.numVerticalFaces(), nf);
      if (env.numUnbalancedSilhouetteVertices() != 0) {
         throw new TestException (
            name+": "+env.numUnbalancedSilhouetteVertices()+
            " unbalanced silhouette vertices");
      }
      // silhouette edges join a front face and a non-front face, and the
      // front face lies to the left of the directed edge
      int nsil = 0;
      for (int e=0; e<env.numEdges(); e++) {
         int f0 = env.getEdgeFace (e, 0);
         int f1 = env.getEdgeFace (e, 1);
         boolean front0 = env.getFaceClass(f0) == EnvelopeSweep.FRONT;
         boolean front1 = env.getFaceClass(f1) == EnvelopeSweep.FRONT;
         checkEquals (name+": silhouette flag for edge "+e,
                      env.isSilhouette(e), front0 != front1);
         if (env.isSilhouette(e)) {
            nsil++;
         }
      }
      checkEquals (name+": silhouette count",
                   env.getSilhouetteEdges().size(), nsil);
      Point3d[] pnts = env.getPoints();
      int[][] tris = env.getTriangles();
      for (int[] se : env.getSilhouetteEdges()) {
         int e = se[2];
         int f = env.getEdgeFace (e, 0);
         if (env.getFaceClass(f) != EnvelopeSweep.FRONT) {
            f = env.getEdgeFace (e, 1);
         }
         // third vertex of the front face must be to the left
         int[] tri = tris[f];
         int vo = -1;
         for (int k=0; k<3; k++) {
            if (tri[k] != se[0] && tri[k] != se[1]) {
               vo = tri[k];
            }
         }
         checkEquals (name+": front face to left of silhouette edge "+e,
                      maspack.geometry.RobustPreds.orient2d (
                         env.getProjectedPoints()[se[0]],
                         env.getProjectedPoints()[se[1]],
                         env.getProjectedPoints()[vo]), 1);
      }
      // signed projected area of a closed mesh sums to zero
      double afront = env.frontProjectedArea();
      double atotal = env.totalProjectedArea();
      if (Math.abs (atotal) > 1e-12*afront) {
         throw new TestException (
            name+": total projected area "+atotal+", front area "+afront);
      }
      // front faces should agree with the normal test n.u > minCos, except
      // for faces whose normal z is within round-off of minCos
      int ndisagree = 0;
      for (int fi=0; fi<nf; fi++) {
         int[] tri = tris[fi];
         Vector3d d1 = new Vector3d();
         Vector3d d2 = new Vector3d();
         Vector3d nrm = new Vector3d();
         d1.sub (pnts[tri[1]], pnts[tri[0]]);
         d2.sub (pnts[tri[2]], pnts[tri[0]]);
         nrm.cross (d1, d2);
         double nz = nrm.z/nrm.norm();
         boolean front = env.getFaceClass(fi) == EnvelopeSweep.FRONT;
         if (front != (nz > minCos)) {
            ndisagree++;
            if (Math.abs(nz-minCos) > 1e-10) {
               throw new TestException (
                  name+": face "+fi+" class "+env.getFaceClass(fi)+
                  " disagrees with normal z "+nz);
            }
         }
      }
      if (verbose) {
         System.out.printf (
            "%-14s front %4d back %4d vert %3d sil %4d disagree %d%n",
            name, env.numFrontFaces(), env.numBackFaces(),
            env.numVerticalFaces(), nsil, ndisagree);
      }
      return env;
   }

   void testBox() {
      PolygonalMesh box = MeshFactory.createBox (2.0, 3.0, 1.0);
      EnvelopeSweep env =
         checkClassification ("box", box, new Vector3d (0, 0, 1));
      checkEquals ("box front faces", env.numFrontFaces(), 2);
      checkEquals ("box back faces", env.numBackFaces(), 2);
      checkEquals ("box vertical faces", env.numVerticalFaces(), 8);
      checkEquals ("box silhouette edges", env.getSilhouetteEdges().size(), 4);
      // reversed direction: front and back swap
      env = checkClassification ("box -z", box, new Vector3d (0, 0, -1));
      checkEquals ("box -z front faces", env.numFrontFaces(), 2);
      checkEquals ("box -z silhouette edges",
                   env.getSilhouetteEdges().size(), 4);
      // tilted: the sides become front or back
      env = checkClassification ("box tilt", box, new Vector3d (1, 1, 5));
      checkEquals ("box tilt vertical faces", env.numVerticalFaces(), 0);
      checkEquals ("box tilt front faces", env.numFrontFaces(), 6);
   }

   void testRecessMeshes() {
      for (String name : RecessBuilderTest.TEST_NAMES) {
         PolygonalMesh meshB = RecessBuilderTest.createMeshB (name);
         Vector3d u = RecessBuilderTest.getInsertionDir (name);
         // as in RecessBuilder, frame F has z = u, so the front faces are
         // the leading faces, which face u
         Vector3d dir = new Vector3d (u);
         checkClassification (name, meshB, dir);
         for (int k=0; k<4; k++) {
            checkClassification (name+"_r", meshB, perturb (dir, 1e-6));
            checkClassification (name+"_t", meshB, perturb (dir, 0.1));
         }
         checkClassification (name+"_c", meshB, dir, 1e-3);
         checkClassification (name+"_ct", meshB, perturb (dir, 0.1), 1e-3);
         for (int k=0; k<4; k++) {
            Vector3d rdir = new Vector3d();
            rdir.setRandom();
            checkClassification (name+"_rand", meshB, rdir);
         }
      }
   }


   // ---------------- phase 3: overlay ----------------

   int myNumOverlayChecks = 0;

   /**
    * Returns the distance from p to segment (a,b) in 2D, and the parameter
    * of the nearest point in t[0].
    */
   static double segDistance (Point2d p, Point2d a, Point2d b, double[] t) {
      double dx = b.x-a.x, dy = b.y-a.y;
      double s = ((p.x-a.x)*dx + (p.y-a.y)*dy)/(dx*dx+dy*dy);
      t[0] = s;
      s = Math.max (0, Math.min (1, s));
      return Math.hypot (a.x+s*dx-p.x, a.y+s*dy-p.y);
   }

   /**
    * Checks the overlay of an EnvelopeSweep, built with a grid, against
    * the overlay built by testing all pairs, and checks its geometric
    * consistency.
    */
   void checkOverlay (String name, EnvelopeSweep env) {
      env.computeOverlay (true);
      Point2d[] xy = env.getProjectedPoints();
      double size = 0;
      for (Point2d p : xy) {
         size = Math.max (size, Math.max (Math.abs(p.x), Math.abs(p.y)));
      }
      double tol = 1e-12*size;
      double[] t = new double[1];
      int ne = env.numEdges();

      // crossing points lie on both edges and appear in both edge lists
      for (int i=0; i<env.numCrossings(); i++) {
         int pi = env.getCrossingPoint (i);
         Point2d x = env.getPointXY (pi);
         for (int k=0; k<2; k++) {
            int e = env.getCrossingEdge (i, k);
            Point2d a = xy[env.getEdgeVertex(e,0)];
            Point2d b = xy[env.getEdgeVertex(e,1)];
            if (segDistance (x, a, b, t) > tol) {
               throw new TestException (
                  name+": crossing "+i+" is "+segDistance(x,a,b,t)+
                  " from edge "+e);
            }
            boolean inList = false;
            for (int pj : env.getEdgePoints (e)) {
               if (pj == pi) inList = true;
            }
            if (!inList) {
               throw new TestException (
                  name+": crossing "+i+" missing from edge "+e);
            }
         }
      }
      // points along each front edge are on the edge, distinct, and
      // monotone within round-off
      int nfront = 0;
      for (int e=0; e<ne; e++) {
         int[] pts = env.getEdgePoints (e);
         if (env.isFrontEdge (e) != (pts != null)) {
            throw new TestException (name+": edge points for edge "+e);
         }
         if (pts == null) {
            continue;
         }
         nfront++;
         Point2d a = xy[env.getEdgeVertex(e,0)];
         Point2d b = xy[env.getEdgeVertex(e,1)];
         double tprev = Double.NEGATIVE_INFINITY;
         double len = a.distance (b);
         for (int k=0; k<pts.length; k++) {
            Point2d x = env.getPointXY (pts[k]);
            if (segDistance (x, a, b, t) > tol) {
               throw new TestException (
                  name+": point "+pts[k]+" is off edge "+e);
            }
            if (t[0] < tprev - tol/len) {
               throw new TestException (
                  name+": points on edge "+e+" out of order");
            }
            tprev = t[0];
            if (k > 0 && pts[k] == pts[k-1]) {
               throw new TestException (
                  name+": repeated point on edge "+e);
            }
         }
         if (pts[0] != env.getVertexPoint (env.getEdgeVertex(e,0)) ||
             pts[pts.length-1] != env.getVertexPoint (env.getEdgeVertex(e,1))) {
            throw new TestException (name+": end points of edge "+e);
         }
      }
      // brute force: silhouette vertices lying on front edges must appear
      // in their lists, and vertices with equal projections must share a
      // point
      for (int[] se : env.getSilhouetteEdges()) {
         for (int k=0; k<2; k++) {
            int v = se[k];
            int pv = env.getVertexPoint (v);
            for (int e=0; e<ne; e++) {
               if (!env.isFrontEdge (e)) {
                  continue;
               }
               int va = env.getEdgeVertex(e,0);
               int vb = env.getEdgeVertex(e,1);
               if (RobustPreds.onSegment2d (xy[v], xy[va], xy[vb])) {
                  boolean inList = false;
                  for (int pj : env.getEdgePoints (e)) {
                     if (pj == pv) inList = true;
                  }
                  if (!inList) {
                     throw new TestException (
                        name+": silhouette vertex "+v+
                        " missing from edge "+e);
                  }
               }
            }
         }
      }
      // compare with all-pairs testing
      int ncross = env.numCrossings();
      int npnts = env.numPoints();
      int ncoll = env.getCollinearPairs().size();
      int[][] gridPts = new int[ne][];
      Point2d[] gridXY = new Point2d[npnts];
      for (int e=0; e<ne; e++) {
         gridPts[e] = env.getEdgePoints (e);
      }
      for (int i=0; i<npnts; i++) {
         gridXY[i] = env.getPointXY (i);
      }
      int ncand = env.numCandidatePairs();
      env.computeOverlay (false);
      checkEquals (name+": crossings, grid vs all pairs",
                   env.numCrossings(), ncross);
      checkEquals (name+": points, grid vs all pairs",
                   env.numPoints(), npnts);
      checkEquals (name+": collinear pairs, grid vs all pairs",
                   env.getCollinearPairs().size(), ncoll);
      for (int e=0; e<ne; e++) {
         int[] pts = env.getEdgePoints (e);
         if (pts == null) {
            continue;
         }
         if (pts.length != gridPts[e].length) {
            throw new TestException (
               name+": edge "+e+" point count, grid vs all pairs");
         }
         for (int k=0; k<pts.length; k++) {
            if (env.getPointXY(pts[k]).distance (gridXY[gridPts[e][k]]) >
                tol) {
               throw new TestException (
                  name+": edge "+e+" point "+k+", grid vs all pairs");
            }
         }
      }
      // count merged nodes: vertices of front edges plus crossings, less
      // the number of points
      if (verbose) {
         System.out.printf (
            "%-16s front edges %5d sil %4d cand %6d cross %5d points %5d "+
            "collinear %3d%n", name, nfront, env.getSilhouetteEdges().size(),
            ncand, ncross, npnts, ncoll);
      }
      myNumOverlayChecks++;
      checkFaceSplits (name, env);
      checkVisibility (name, env);
      checkSolid (name, env);
   }

   // ---------------- phase 6: solid ----------------

   /**
    * Counts the edge-face pairs of a mesh, with no vertex in common, for
    * which the edge intersects the face, as determined by exact predicates
    * with symbolic perturbation.
    */
   int countEdgeFaceCrossings (PolygonalMesh mesh) {
      Point3d pmin = new Point3d();
      Point3d pmax = new Point3d();
      mesh.getLocalBounds (pmin, pmax);
      myTouchTol = 1e-10*pmin.distance (pmax);
      myNumTouches = 0;
      maspack.geometry.BVTree bvh = mesh.getBVTree();
      ArrayList<maspack.geometry.BVNode> nodes1 = new ArrayList<>();
      ArrayList<maspack.geometry.BVNode> nodes2 = new ArrayList<>();
      bvh.intersectTree (
         nodes1, nodes2, bvh, new maspack.matrix.RigidTransform3d());
      java.util.HashSet<Long> tested = new java.util.HashSet<>();
      long nf = mesh.numFaces();
      int count = 0;
      for (int i=0; i<nodes1.size(); i++) {
         for (maspack.geometry.Boundable b1 : nodes1.get(i).getElements()) {
            for (maspack.geometry.Boundable b2 :
                    nodes2.get(i).getElements()) {
               if (b1 == b2) {
                  continue;
               }
               Face fa = (Face)b1;
               Face fb = (Face)b2;
               if (!tested.add (fa.getIndex()*nf + fb.getIndex())) {
                  continue;
               }
               if (edgesCrossFace (fa, fb)) {
                  count++;
               }
            }
         }
      }
      return count;
   }

   private boolean edgesCrossFace (Face fa, Face fb) {
      Vertex3d[] ta = fa.getTriVertices();
      Vertex3d[] tb = fb.getTriVertices();
      for (int k=0; k<3; k++) {
         Vertex3d v0 = ta[k];
         Vertex3d v1 = ta[(k+1)%3];
         if (v0 == tb[0] || v0 == tb[1] || v0 == tb[2] ||
             v1 == tb[0] || v1 == tb[1] || v1 == tb[2]) {
            continue;
         }
         Point3d ipnt = new Point3d();
         int rc = maspack.geometry.RobustPreds.intersectSegmentTriangle (
            ipnt, v0.getIndex(), v0.pnt, v1.getIndex(), v1.pnt,
            tb[0].getIndex(), tb[0].pnt, tb[1].getIndex(), tb[1].pnt,
            tb[2].getIndex(), tb[2].pnt);
         if (rc != 0) {
            // Ignore touching within rounding: the intersection point
            // must be clear of the face boundary and the edge's ends. (The
            // planes of sliver faces are ill-conditioned, so distances to
            // them are not used.)
            double d0 = Math.min (
               ipnt.distance (v0.pnt), ipnt.distance (v1.pnt));
            double d1 = Math.min (
               segDistance (ipnt, tb[0].pnt, tb[1].pnt), Math.min (
                  segDistance (ipnt, tb[1].pnt, tb[2].pnt),
                  segDistance (ipnt, tb[2].pnt, tb[0].pnt)));
            if (Math.min (d0, d1) <= myTouchTol) {
               myNumTouches++;
               continue;
            }
            if (verbose) {
               System.out.println (
                  "  crossing: edge "+v0.getIndex()+"-"+v1.getIndex()+
                  " ("+v0.pnt.toString("%.7f")+") -> ("+
                  v1.pnt.toString("%.7f")+"), face "+tb[0].getIndex()+" ("+
                  tb[0].pnt.toString("%.7f")+") "+tb[1].getIndex()+" ("+
                  tb[1].pnt.toString("%.7f")+") "+tb[2].getIndex()+" ("+
                  tb[2].pnt.toString("%.7f")+"), depths "+d0+" "+d1);
            }
            return true;
         }
      }
      return false;
   }

   private static double segDistance (Point3d p, Point3d a, Point3d b) {
      maspack.matrix.Vector3d ab = new maspack.matrix.Vector3d();
      maspack.matrix.Vector3d ap = new maspack.matrix.Vector3d();
      ab.sub (b, a);
      ap.sub (p, a);
      double len2 = ab.normSquared();
      double t = (len2 > 0 ? ap.dot(ab)/len2 : 0);
      t = Math.max (0, Math.min (1, t));
      ap.scaledAdd (-t, ab);
      return ap.norm();
   }

   int myNumTouches;
   double myTouchTol;

   /**
    * Checks the solid built from an EnvelopeSweep: closed and manifold
    * when capped, manifold when open, free of self-intersections, and with
    * volume equal to the integral of (h - zlow) over the visible floor.
    */
   void checkSolid (String name, EnvelopeSweep env) {
      Point3d[] pnts = env.getPoints();
      double zmin = Double.POSITIVE_INFINITY;
      double zmax = Double.NEGATIVE_INFINITY;
      for (Point3d p : pnts) {
         zmin = Math.min (zmin, p.z);
         zmax = Math.max (zmax, p.z);
      }
      double zlow = zmin - 0.5*(zmax-zmin) - 0.1;
      PolygonalMesh solid = env.createSolid (zlow, /*closed=*/true);
      if (env.numOverlapErrors() > 0 || env.numCapFailures() > 0) {
         throw new TestException (
            name+": "+env.numOverlapErrors()+" overlap errors, "+
            env.numCapFailures()+" cap failures");
      }
      maspack.geometry.PolygonalMeshCheck chk =
         new maspack.geometry.PolygonalMeshCheck();
      chk.check (solid, true);
      if (!chk.isClosed() || !chk.isManifold()) {
         throw new TestException (
            name+": solid closed="+chk.isClosed()+" manifold="+
            chk.isManifold()+", open edges "+chk.getOpenEdges().size()+
            ", non-manifold edges "+chk.getNonManifoldEdges().size()+
            ", non-manifold vertices "+chk.getNonManifoldVertices().size());
      }
      int nzeroArea = chk.getZeroAreaFaces().size();
      // The solid has slender walls and steep floor strips, for which the
      // tolerance-based self-intersection test of PolygonalMeshCheck gives
      // false positives at any tolerance, so use an exact test.
      int nself = countEdgeFaceCrossings (solid);
      if (nself > 0) {
         throw new TestException (
            name+": solid has "+nself+" edge-face crossings");
      }
      // expected volume: integral of (h - zlow) over the visible floor
      double vol = 0;
      double[] lam = new double[3];
      int[][] tris = env.getTriangles();
      for (int fi=0; fi<tris.length; fi++) {
         EnvelopeSweep.FaceSplit fs = env.getFaceSplit (fi);
         if (fs == null) {
            continue;
         }
         for (int i=0; i<fs.tris.size(); i++) {
            if (!fs.cellVisible[fs.triCells.get(i)]) {
               continue;
            }
            int[] t = fs.tris.get(i);
            Point2d p0 = env.getPointXY(t[0]);
            Point2d p1 = env.getPointXY(t[1]);
            Point2d p2 = env.getPointXY(t[2]);
            double area = 0.5*((p1.x-p0.x)*(p2.y-p0.y) -
                               (p1.y-p0.y)*(p2.x-p0.x));
            double h = (env.heightOnFace (fi, p0, lam) +
                        env.heightOnFace (fi, p1, lam) +
                        env.heightOnFace (fi, p2, lam))/3 - zlow;
            vol += area*h;
         }
      }
      double svol = solid.computeVolume();
      if (env.numNotchFills() > 0) {
         // filling only adds to the solid
         if (svol < vol - 1e-8*Math.abs(vol)) {
            throw new TestException (
               name+": solid volume "+svol+", less than "+vol);
         }
      }
      else if (Math.abs (svol-vol) > 1e-8*Math.abs(vol)) {
         throw new TestException (
            name+": solid volume "+svol+", expected "+vol);
      }
      PolygonalMesh open = env.createSolid (zlow, /*closed=*/false);
      chk.check (open, false);
      if (!chk.isManifold()) {
         throw new TestException (name+": open solid is not manifold");
      }
      if (verbose) {
         System.out.printf (
            "%-16s solid: faces %6d walls %5d zero %3d zero-area %3d "+
            "touches %3d vol %.6g%n", name, solid.numFaces(), env.numWalls(),
            env.numZeroWalls(), nzeroArea, myNumTouches, svol);
      }
   }

   // ---------------- phase 5: visibility ----------------

   double myLastVisibleArea;

   /**
    * Describes the cell of face fi that contains point c, for diagnosing
    * visibility failures.
    */
   String describeCell (EnvelopeSweep env, int fi, Point2d c) {
      EnvelopeSweep.FaceSplit fs = env.getFaceSplit (fi);
      StringBuilder sb = new StringBuilder();
      for (int i=0; i<fs.tris.size(); i++) {
         int[] t = fs.tris.get(i);
         Point2d p0 = env.getPointXY(t[0]);
         Point2d p1 = env.getPointXY(t[1]);
         Point2d p2 = env.getPointXY(t[2]);
         double det = (p1.x-p0.x)*(p2.y-p0.y) - (p1.y-p0.y)*(p2.x-p0.x);
         double l1 = ((c.x-p0.x)*(p2.y-p0.y) - (c.y-p0.y)*(p2.x-p0.x))/det;
         double l2 = ((p1.x-p0.x)*(c.y-p0.y) - (p1.y-p0.y)*(c.x-p0.x))/det;
         if (Math.min (1-l1-l2, Math.min (l1, l2)) > 0) {
            int cell = fs.triCells.get(i);
            int comp = fs.cellComponent[cell];
            int pf = env.getProbeFace (comp);
            Point2d pc = env.getProbePoint (comp);
            sb.append ("\n  in tri "+i+" cell "+cell+" visible "+
                       fs.cellVisible[cell]+" comp "+comp+
                       ", probe face "+pf+" at "+pc+" covered by "+
                       env.coveringFace (pf, pc)+"; cover at c: "+
                       env.coveringFace (fi, c));
            int nc = 0;
            for (int f=0; f<env.getTriangles().length; f++) {
               EnvelopeSweep.FaceSplit fsf = env.getFaceSplit (f);
               if (fsf == null) continue;
               for (int ci=0; ci<fsf.numCells; ci++) {
                  if (fsf.cellComponent[ci] == comp) {
                     sb.append ("\n    comp member: face "+f+" cell "+ci);
                     if (++nc > 20) return sb.toString();
                  }
               }
            }
         }
      }
      return sb.toString();
   }

   /**
    * Checks cell visibility by sampling: at each sample point, the
    * topmost front face found by brute force must be the face of the
    * single visible triangle containing the point, and if no front face
    * covers the point, no visible triangle may contain it. Samples near
    * face or triangle boundaries, or with near-ties in height, are
    * skipped.
    */
   void checkVisibility (String name, EnvelopeSweep env) {
      env.computeVisibility();
      if (env.numWeakProbes() > 0) {
         throw new TestException (
            name+": "+env.numWeakProbes()+" weak probes, min radius "+
            env.getMinProbeRadius());
      }
      int[][] tris = env.getTriangles();
      Point2d[] xy = env.getProjectedPoints();
      ArrayList<Point2d[]> vtris = new ArrayList<>();
      ArrayList<Integer> vfaces = new ArrayList<>();
      double area = 0;
      int nvisCells = 0;
      int ncells = 0;
      for (int fi=0; fi<tris.length; fi++) {
         EnvelopeSweep.FaceSplit fs = env.getFaceSplit (fi);
         if (fs == null) {
            continue;
         }
         ncells += fs.numCells;
         for (boolean vis : fs.cellVisible) {
            if (vis) nvisCells++;
         }
         for (int i=0; i<fs.tris.size(); i++) {
            if (fs.cellVisible[fs.triCells.get(i)]) {
               int[] t = fs.tris.get(i);
               Point2d[] pt = new Point2d[] {
                  env.getPointXY(t[0]), env.getPointXY(t[1]),
                  env.getPointXY(t[2]) };
               vtris.add (pt);
               vfaces.add (fi);
               area += 0.5*((pt[1].x-pt[0].x)*(pt[2].y-pt[0].y) -
                            (pt[1].y-pt[0].y)*(pt[2].x-pt[0].x));
            }
         }
      }
      myLastVisibleArea = area;
      double xlo = Double.POSITIVE_INFINITY, ylo = Double.POSITIVE_INFINITY;
      double xhi = Double.NEGATIVE_INFINITY, yhi = Double.NEGATIVE_INFINITY;
      for (Point2d p : xy) {
         xlo = Math.min (xlo, p.x); xhi = Math.max (xhi, p.x);
         ylo = Math.min (ylo, p.y); yhi = Math.max (yhi, p.y);
      }
      double size = Math.hypot (xhi-xlo, yhi-ylo);
      double eps = 1e-9;
      double[] lam = new double[3];
      int nsamp = 2000;
      int nchecked = 0;
      Point2d c = new Point2d();
      for (int s=0; s<nsamp; s++) {
         c.x = xlo + (xhi-xlo)*(1.1*myRand.nextDouble()-0.05);
         c.y = ylo + (yhi-ylo)*(1.1*myRand.nextDouble()-0.05);
         // brute force topmost front face
         int top = -1;
         double z0 = Double.NEGATIVE_INFINITY; // highest
         double z1 = Double.NEGATIVE_INFINITY; // second highest
         boolean ambiguous = false;
         for (int fi=0; fi<tris.length && !ambiguous; fi++) {
            if (env.getFaceClass(fi) != EnvelopeSweep.FRONT) {
               continue;
            }
            double z = env.heightOnFace (fi, c, lam);
            double m = Math.min (lam[0], Math.min (lam[1], lam[2]));
            if (Math.abs (m) < eps) {
               ambiguous = true;
            }
            else if (m > 0) {
               if (z > z0) {
                  z1 = z0;
                  z0 = z;
                  top = fi;
               }
               else if (z > z1) {
                  z1 = z;
               }
            }
         }
         if (ambiguous || (top != -1 && z0-z1 < eps*size)) {
            continue;
         }
         int count = 0;
         int face = -1;
         for (int i=0; i<vtris.size() && !ambiguous; i++) {
            Point2d[] pt = vtris.get(i);
            double det = (pt[1].x-pt[0].x)*(pt[2].y-pt[0].y) -
                         (pt[1].y-pt[0].y)*(pt[2].x-pt[0].x);
            double l1 = ((c.x-pt[0].x)*(pt[2].y-pt[0].y) -
                         (c.y-pt[0].y)*(pt[2].x-pt[0].x))/det;
            double l2 = ((pt[1].x-pt[0].x)*(c.y-pt[0].y) -
                         (pt[1].y-pt[0].y)*(c.x-pt[0].x))/det;
            double m = Math.min (1-l1-l2, Math.min (l1, l2));
            if (Math.abs (m) < eps) {
               ambiguous = true;
            }
            else if (m > 0) {
               count++;
               face = vfaces.get(i);
            }
         }
         if (ambiguous) {
            continue;
         }
         nchecked++;
         if (top == -1) {
            if (count != 0) {
               throw new TestException (
                  name+": uncovered point "+c+" is in "+count+
                  " visible triangles");
            }
         }
         else if (count != 1 || face != top) {
            throw new TestException (
               name+": point "+c+" with top face "+top+" is in "+count+
               " visible triangles, last of face "+face+
               describeCell (env, top, c));
         }
      }
      if (nchecked < nsamp/2) {
         throw new TestException (
            name+": only "+nchecked+" of "+nsamp+" samples checked");
      }
      if (verbose) {
         System.out.printf (
            "%-16s visibility: comps %5d cells %5d/%5d visible, area %.6g, "+
            "min probe r %.2e, checked %d%n", name,
            env.numVisibilityComponents(), nvisCells, ncells, area,
            env.getMinProbeRadius(), nchecked);
      }
   }

   // ---------------- phase 4: face splits ----------------

   int myTotalHoles = 0;

   static long edgeKey (int u, int v) {
      return ((long)u << 32) | (v & 0xffffffffL);
   }

   /**
    * Checks the face splits of an EnvelopeSweep: each front face must be
    * triangulated conformingly, with its boundary pieces and inner edges
    * as triangle edges, and with the correct total area.
    */
   void checkFaceSplits (String name, EnvelopeSweep env) {
      env.computeFaceSplits();
      int[][] tris = env.getTriangles();
      if (env.numSplitFailures() > 0) {
         StringBuilder sb = new StringBuilder();
         for (int fi=0; fi<tris.length; fi++) {
            EnvelopeSweep.FaceSplit fs = env.getFaceSplit (fi);
            if (fs != null && fs.error != null) {
               sb.append ("\n  face "+fi+": "+fs.error);
            }
         }
         throw new TestException (
            name+": "+env.numSplitFailures()+" face split failures"+sb);
      }
      Point2d[] xy = env.getProjectedPoints();
      int ntris = 0;
      int ncells = 0;
      int nholes = 0;
      int ninner = 0;
      for (int fi=0; fi<tris.length; fi++) {
         EnvelopeSweep.FaceSplit fs = env.getFaceSplit (fi);
         if ((fs != null) != (env.getFaceClass(fi) == EnvelopeSweep.FRONT)) {
            throw new TestException (name+": split for face "+fi);
         }
         if (fs == null) {
            continue;
         }
         String fname = name+" face "+fi;
         ntris += fs.tris.size();
         ncells += fs.numCells;
         nholes += fs.numHoles;
         ninner += fs.innerEdges.size();
         // directed edges of the triangles, with their cells
         HashMap<Long,Integer> edgeCells = new HashMap<>();
         double area = 0;
         for (int i=0; i<fs.tris.size(); i++) {
            int[] t = fs.tris.get(i);
            if (env.orientPoints (t[0], t[1], t[2]) <= 0) {
               throw new TestException (fname+": triangle "+i+" not ccw");
            }
            for (int k=0; k<3; k++) {
               long key = edgeKey (t[k], t[(k+1)%3]);
               if (edgeCells.put (key, fs.triCells.get(i)) != null) {
                  throw new TestException (
                     fname+": repeated directed edge "+t[k]+","+t[(k+1)%3]);
               }
            }
            Point2d p0 = env.getPointXY (t[0]);
            Point2d p1 = env.getPointXY (t[1]);
            Point2d p2 = env.getPointXY (t[2]);
            area += 0.5*((p1.x-p0.x)*(p2.y-p0.y) - (p1.y-p0.y)*(p2.x-p0.x));
         }
         // boundary pieces appear once, in the boundary direction
         HashSet<Long> bkeys = new HashSet<>();
         int nb = fs.boundary.length;
         for (int i=0; i<nb; i++) {
            int u = fs.boundary[i];
            int v = fs.boundary[(i+1)%nb];
            bkeys.add (edgeKey (u, v));
            if (!edgeCells.containsKey (edgeKey (u, v))) {
               throw new TestException (
                  fname+": boundary piece "+u+","+v+" missing");
            }
         }
         // inner edges appear in both directions
         HashSet<Long> ikeys = new HashSet<>();
         for (int[] ie : fs.innerEdges) {
            ikeys.add (edgeKey (ie[0], ie[1]));
            ikeys.add (edgeKey (ie[1], ie[0]));
            if (!edgeCells.containsKey (edgeKey (ie[0], ie[1])) ||
                !edgeCells.containsKey (edgeKey (ie[1], ie[0]))) {
               throw new TestException (
                  fname+": inner edge "+ie[0]+","+ie[1]+" missing");
            }
         }
         // every other directed edge has its twin, in the same cell
         for (long key : edgeCells.keySet()) {
            if (bkeys.contains (key)) {
               continue;
            }
            int u = (int)(key >> 32);
            int v = (int)key;
            Integer c = edgeCells.get (edgeKey (v, u));
            if (c == null) {
               throw new TestException (
                  fname+": edge "+u+","+v+" has no twin");
            }
            if (!ikeys.contains (key) && !c.equals (edgeCells.get (key))) {
               throw new TestException (
                  fname+": cells differ across edge "+u+","+v);
            }
         }
         // total area
         int[] tri = tris[fi];
         Point2d a = xy[tri[0]], b = xy[tri[1]], c = xy[tri[2]];
         double tarea = 0.5*((b.x-a.x)*(c.y-a.y) - (b.y-a.y)*(c.x-a.x));
         if (Math.abs (area-tarea) > 1e-9*tarea + 1e-15) {
            throw new TestException (
               fname+": area "+area+" differs from face area "+tarea);
         }
      }
      myTotalHoles += nholes;
      if (verbose) {
         System.out.printf (
            "%-16s split: tris %6d cells %5d inner %5d holes %3d%n",
            name, ntris, ncells, ninner, nholes);
      }
   }

   /**
    * Creates a big box, [0,4]x[0,4]x[0,1], whose top consists of two
    * triangles, with a small box floating above the interior of one of
    * them, and if nested is true, a smaller box above that.
    */
   PolygonalMesh createFloatingBoxes (boolean nested) {
      PolygonalMesh mesh = MeshFactory.createBox (
         4.0, 4.0, 1.0, new Point3d (2, 2, 0.5), 1, 1, 1);
      mesh.addMesh (MeshFactory.createBox (
         0.4, 0.4, 0.4, new Point3d (3.0, 0.5, 2), 1, 1, 1));
      if (nested) {
         mesh.addMesh (MeshFactory.createBox (
            0.2, 0.2, 0.2, new Point3d (3.0, 0.5, 3), 1, 1, 1));
      }
      return mesh;
   }

   void testHoles() {
      Vector3d zdir = new Vector3d (0, 0, 1);
      for (int nested=0; nested<2; nested++) {
         PolygonalMesh mesh = createFloatingBoxes (nested==1);
         String name = "floating"+(nested==1 ? "N" : "");
         int nholes0 = myTotalHoles;
         checkOverlay (name, new EnvelopeSweep (mesh, zdir));
         // the projection is [0,4]x[0,4]
         if (Math.abs (myLastVisibleArea - 16.0) > 1e-12) {
            throw new TestException (
               name+": visible area "+myLastVisibleArea+", expected 16");
         }
         if (myTotalHoles == nholes0) {
            throw new TestException (name+": no holes found");
         }
         for (int k=0; k<3; k++) {
            checkOverlay (name+"_r",
                          new EnvelopeSweep (mesh, perturb (zdir, 1e-6)));
            checkOverlay (name+"_t",
                          new EnvelopeSweep (mesh, perturb (zdir, 0.1)));
         }
      }
   }

   /**
    * Creates a mesh from two or three boxes: box1 is [0,2]x[0,2]x[0,1];
    * box2, [1,3]x[0,2]x[1.1,2.1], overhangs it with collinear edges; and
    * box3, [0,0.9]x[0,1]x[1.1,2.1] (if stacked is true), lies above box1
    * with edges collinear with those of box1 and vertices whose projections
    * coincide with those of box1. The boxes do not touch, since the
    * envelope does not yet handle B touching itself.
    */
   PolygonalMesh createSteppedBoxes (int ndiv, boolean stacked) {
      PolygonalMesh mesh = MeshFactory.createBox (
         2.0, 2.0, 1.0, new Point3d (1, 1, 0.5), ndiv, ndiv, ndiv);
      mesh.addMesh (MeshFactory.createBox (
         2.0, 2.0, 1.0, new Point3d (2, 1, 1.6), ndiv, ndiv, ndiv));
      if (stacked) {
         mesh.addMesh (MeshFactory.createBox (
            0.9, 1.0, 1.0, new Point3d (0.45, 0.5, 1.6), ndiv, ndiv, ndiv));
      }
      return mesh;
   }

   void testOverlay() {
      Vector3d zdir = new Vector3d (0, 0, 1);
      for (int ndiv=1; ndiv<=3; ndiv++) {
         for (int stacked=0; stacked<2; stacked++) {
            PolygonalMesh mesh = createSteppedBoxes (ndiv, stacked==1);
            String name = "boxes"+ndiv+(stacked==1 ? "s" : "");
            checkOverlay (name, new EnvelopeSweep (mesh, zdir));
            // the projection is [0,3]x[0,2]
            if (Math.abs (myLastVisibleArea - 6.0) > 1e-12) {
               throw new TestException (
                  name+": visible area "+myLastVisibleArea+", expected 6");
            }
            checkOverlay (name+"_r",
                          new EnvelopeSweep (mesh, perturb (zdir, 1e-6)));
            checkOverlay (name+"_t",
                          new EnvelopeSweep (mesh, perturb (zdir, 0.1)));
         }
      }
      for (String name : RecessBuilderTest.TEST_NAMES) {
         PolygonalMesh meshB = RecessBuilderTest.createMeshB (name);
         Vector3d u = RecessBuilderTest.getInsertionDir (name);
         // default minimum front cosine
         checkOverlay (name, new EnvelopeSweep (meshB, u));
         for (int k=0; k<2; k++) {
            checkOverlay (name+"_r", new EnvelopeSweep (
                             meshB, perturb (u, 1e-6)));
            checkOverlay (name+"_t", new EnvelopeSweep (
                             meshB, perturb (u, 0.1)));
         }
      }
   }

   /**
    * Checks the solids with notch filling enabled.
    */
   void testFills() {
      for (String name : RecessBuilderTest.TEST_NAMES) {
         PolygonalMesh meshB = RecessBuilderTest.createMeshB (name);
         Vector3d u = RecessBuilderTest.getInsertionDir (name);
         for (int k=0; k<3; k++) {
            Vector3d uk = (k == 0 ? u : perturb (u, k == 1 ? 1e-6 : 0.1));
            String namek = name + (k == 0 ? "" : (k == 1 ? "_r" : "_t"));
            EnvelopeSweep env = new EnvelopeSweep (meshB, uk);
            env.setNotchWidth (0.04);
            checkSolid (namek+"_fill", env);
            if (verbose) {
               System.out.printf (
                  "%-20s notch fills %d%n", namek, env.numNotchFills());
            }
         }
      }
   }

   public void test() {
      testBox();
      testRecessMeshes();
      testOverlay();
      testHoles();
      testFills();
   }

   public static void main (String[] args) {
      EnvelopeSweepTest tester = new EnvelopeSweepTest();
      for (String arg : args) {
         if (arg.equals ("-verbose")) {
            tester.verbose = true;
         }
      }
      tester.runtest();
   }
}
