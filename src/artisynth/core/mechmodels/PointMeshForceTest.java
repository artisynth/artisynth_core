/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.mechmodels;

import java.util.ArrayList;

import artisynth.core.mechmodels.PointMeshForce.ForceType;
import maspack.geometry.MeshFactory;
import maspack.geometry.PolygonalMesh;
import maspack.matrix.Matrix3d;
import maspack.matrix.Matrix3x3Block;
import maspack.matrix.Point3d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.SparseNumberedBlockMatrix;
import maspack.matrix.Vector3d;
import maspack.util.RandomGenerator;
import maspack.util.TestException;
import maspack.util.UnitTest;

/**
 * Tests PointMeshForce: computed forces, and the position and velocity
 * Jacobians, for points whose nearest mesh feature is a face, edge or
 * vertex.
 */
public class PointMeshForceTest extends UnitTest {

   static final double STIFFNESS = 20.0;
   static final double DAMPING = 3.0;

   // box half-widths
   static final double HX = 0.5;
   static final double HY = 0.3;
   static final double HZ = 0.2;

   // finite difference increment and Jacobian error tolerance
   static final double FD_INC = 1e-6;
   static final double FD_TOL = 1e-6;

   // pose of the mesh, so that its local and world frames differ
   RigidTransform3d myTMW = new RigidTransform3d (0.3, -0.2, 0.1, 0.4, 0.7, 1.1);

   FixedMeshBody createBoxBody() {
      PolygonalMesh mesh = MeshFactory.createBox (2*HX, 2*HY, 2*HZ);
      FixedMeshBody body = new FixedMeshBody (mesh);
      body.setPose (myTMW);
      return body;
   }

   FixedMeshBody createIrregularBody() {
      // anisotropically scaled icosahedron: convex, with non-orthogonal
      // edges and vertices of varying valence
      PolygonalMesh mesh = MeshFactory.createIcosahedron (0.5);
      mesh.scale (1.0, 0.7, 0.45);
      FixedMeshBody body = new FixedMeshBody (mesh);
      body.setPose (myTMW);
      return body;
   }

   /**
    * Feature regions of the box (in local coordinates) used for placing
    * points: the number of coordinates that lie outside the box range
    * determines whether the nearest point is on a face (0 or 1), edge (2) or
    * vertex (3).
    */
   Point3d boxPoint (int noutside, boolean inside) {
      double[] h = new double[] { HX, HY, HZ };
      double[] x = new double[3];
      if (inside) {
         // choose a nearest face, with the point clearly closer to it than
         // to any other face
         int k = RandomGenerator.nextInt (0, 2);
         double gap = RandomGenerator.nextDouble (0.02, 0.15);
         for (int i=0; i<3; i++) {
            if (i == k) {
               x[i] = h[i] - gap;
            }
            else {
               x[i] = RandomGenerator.nextDouble (0, h[i]-gap-0.02);
            }
         }
      }
      else {
         // the first 'noutside' axes of a random permutation lie outside
         int[] perm = new int[] { 0, 1, 2 };
         for (int j=2; j>0; j--) {
            int k = RandomGenerator.nextInt (0, j);
            int tmp = perm[j]; perm[j] = perm[k]; perm[k] = tmp;
         }
         for (int j=0; j<3; j++) {
            int i = perm[j];
            if (j < noutside) {
               x[i] = h[i] + RandomGenerator.nextDouble (0.02, 0.2);
            }
            else {
               x[i] = RandomGenerator.nextDouble (0, h[i]-0.02);
            }
         }
      }
      // random octant
      for (int i=0; i<3; i++) {
         if (RandomGenerator.nextBoolean()) {
            x[i] = -x[i];
         }
      }
      Point3d p = new Point3d (x[0], x[1], x[2]);
      p.transform (myTMW);
      return p;
   }

   /**
    * Computes the signed distance and outward normal of a world point with
    * respect to the box.
    */
   double boxDistance (Vector3d nrm, Point3d pw) {
      Point3d p = new Point3d();
      p.inverseTransform (myTMW, pw);
      double[] h = new double[] { HX, HY, HZ };
      Vector3d e = new Vector3d();
      double maxe = -Double.MAX_VALUE;
      int maxi = -1;
      for (int i=0; i<3; i++) {
         double ei = Math.abs(p.get(i)) - h[i];
         e.set (i, ei);
         if (ei > maxe) {
            maxe = ei;
            maxi = i;
         }
      }
      double d;
      if (maxe <= 0) {
         // inside
         nrm.setZero();
         nrm.set (maxi, Math.signum (p.get(maxi)));
         d = maxe;
      }
      else {
         for (int i=0; i<3; i++) {
            nrm.set (i, Math.max(e.get(i),0)*Math.signum(p.get(i)));
         }
         d = nrm.norm();
         nrm.scale (1/d);
      }
      nrm.transform (myTMW);
      return d;
   }

   /**
    * Expected force for a point with signed distance d, outward normal nrm
    * and velocity vel.
    */
   void expectedForce (
      Vector3d f, PointMeshForce pmf, double d, Vector3d nrm, Vector3d vel) {
      if (pmf.getUnilateral() && d > 0) {
         f.setZero();
         return;
      }
      double k = pmf.getStiffness();
      double fmag;
      if (pmf.getForceType() == ForceType.LINEAR) {
         fmag = -k*d;
      }
      else {
         fmag = -k*Math.signum(d)*d*d;
      }
      fmag -= pmf.getDamping()*nrm.dot(vel);
      f.scale (fmag, nrm);
   }

   /**
    * Creates a set of particles, each assigned a distinct solve index, and
    * adds them to the force.
    */
   ArrayList<Particle> addParticles (
      PointMeshForce pmf, ArrayList<Point3d> positions) {
      ArrayList<Particle> parts = new ArrayList<>();
      for (int i=0; i<positions.size(); i++) {
         Particle p = new Particle (1.0, positions.get(i));
         p.setSolveIndex (i);
         pmf.addPoint (p);
         parts.add (p);
      }
      return parts;
   }

   SparseNumberedBlockMatrix createMatrix (int npnts) {
      int[] sizes = new int[npnts];
      for (int i=0; i<npnts; i++) {
         sizes[i] = 3;
      }
      SparseNumberedBlockMatrix M = new SparseNumberedBlockMatrix (sizes);
      for (int i=0; i<npnts; i++) {
         M.addBlock (i, i, new Matrix3x3Block());
      }
      return M;
   }

   void setForceParams (
      PointMeshForce pmf, ForceType type, boolean unilateral, double damping) {
      pmf.setForceType (type);
      pmf.setUnilateral (unilateral);
      pmf.setStiffness (STIFFNESS);
      pmf.setDamping (damping);
   }

   /**
    * Checks computed forces against the analytic box distance, for points
    * in all feature regions, inside and outside.
    */
   void testBoxForces() {
      FixedMeshBody body = createBoxBody();
      PointMeshForce pmf = new PointMeshForce (body);
      ArrayList<Point3d> positions = new ArrayList<>();
      for (int i=0; i<20; i++) {
         positions.add (boxPoint (0, /*inside*/true));
         for (int nout=1; nout<=3; nout++) {
            positions.add (boxPoint (nout, /*inside*/false));
         }
      }
      // also include points well outside the mesh's bounding volumes
      positions.add (new Point3d (3, 0.1, -0.2));
      positions.add (new Point3d (-2, 4, 1));
      ArrayList<Particle> parts = addParticles (pmf, positions);
      for (Particle p : parts) {
         Vector3d vel = new Vector3d();
         vel.setRandom();
         p.setVelocity (vel);
      }
      Vector3d f = new Vector3d();
      Vector3d fchk = new Vector3d();
      Vector3d nrm = new Vector3d();
      for (ForceType type : ForceType.values()) {
         for (boolean unilateral : new boolean[] { true, false }) {
            setForceParams (pmf, type, unilateral, DAMPING);
            for (int i=0; i<parts.size(); i++) {
               Particle p = parts.get(i);
               double d = boxDistance (nrm, p.getPosition());
               expectedForce (fchk, pmf, d, nrm, p.getVelocity());
               pmf.computePointForce (f, i);
               if (!f.epsilonEquals (fchk, 1e-10*(1+fchk.norm()))) {
                  throw new TestException (
                     "type="+type+" unilateral="+unilateral+" point "+i+
                     ": force="+f.toString("%12.8f")+
                     ", expected "+fchk.toString("%12.8f"));
               }
            }
         }
      }
      // check that applyForces() agrees with computePointForce()
      setForceParams (pmf, ForceType.LINEAR, false, DAMPING);
      for (Particle p : parts) {
         p.zeroForces();
      }
      pmf.applyForces (0);
      for (int i=0; i<parts.size(); i++) {
         pmf.computePointForce (fchk, i);
         checkEquals (
            "applyForces, point "+i, parts.get(i).getForce(), fchk, 1e-12);
      }
      // disabled force should be zero
      pmf.setEnabled (false);
      for (Particle p : parts) {
         p.zeroForces();
      }
      pmf.applyForces (0);
      for (int i=0; i<parts.size(); i++) {
         pmf.computePointForce (f, i);
         checkEquals ("disabled force, point "+i, f, new Vector3d(), 0);
         checkEquals (
            "disabled applyForces, point "+i,
            parts.get(i).getForce(), new Vector3d(), 0);
      }
   }

   /**
    * Computes a numeric Jacobian block of the force on point i with respect
    * to either its position or velocity, using central differences. Returns
    * false if the forward and backward differences disagree, indicating that
    * the point is too close to a boundary between feature regions.
    */
   boolean numericJacobian (
      Matrix3d J, PointMeshForce pmf, Particle p, int i, boolean usePos) {
      Vector3d x0 = new Vector3d (usePos ? p.getPosition() : p.getVelocity());
      Vector3d x = new Vector3d();
      Vector3d f0 = new Vector3d();
      Vector3d fp = new Vector3d();
      Vector3d fm = new Vector3d();
      pmf.computePointForce (f0, i);
      boolean consistent = true;
      for (int j=0; j<3; j++) {
         x.set (x0);
         x.set (j, x.get(j)+FD_INC);
         setValue (p, x, usePos);
         pmf.computePointForce (fp, i);
         x.set (x0);
         x.set (j, x.get(j)-FD_INC);
         setValue (p, x, usePos);
         pmf.computePointForce (fm, i);
         fp.sub (f0);
         fm.sub (f0);
         fm.negate();
         // fp and fm are now the forward and backward differences
         if (!fp.epsilonEquals (fm, 1e-4*(fp.norm()+fm.norm()) + 1e-8)) {
            consistent = false;
         }
         fp.add (fm);
         fp.scale (1/(2*FD_INC));
         J.setColumn (j, fp);
      }
      setValue (p, x0, usePos);
      return consistent;
   }

   private void setValue (Particle p, Vector3d x, boolean usePos) {
      if (usePos) {
         p.setPosition (new Point3d(x));
      }
      else {
         p.setVelocity (x);
      }
   }

   /**
    * Checks the position and velocity Jacobians against numeric
    * differentiation, for a given set of point positions. Velocities are
    * zero for the position Jacobian check, since the non-symmetric term
    * arising from the damping force's dependence on the normal is
    * deliberately omitted.
    */
   void testJacobians (
      FixedMeshBody body, ArrayList<Point3d> positions, String meshName) {

      PointMeshForce pmf = new PointMeshForce (body);
      ArrayList<Particle> parts = addParticles (pmf, positions);
      int npnts = parts.size();
      int nskipped = 0;
      int ntested = 0;
      Matrix3d Jnum = new Matrix3d();
      Matrix3d Jerr = new Matrix3d();
      for (ForceType type : ForceType.values()) {
         for (boolean unilateral : new boolean[] { true, false }) {
            String caseName =
               meshName+" type="+type+" unilateral="+unilateral;

            // position Jacobian
            setForceParams (pmf, type, unilateral, DAMPING);
            for (Particle p : parts) {
               p.setVelocity (Vector3d.ZERO);
            }
            SparseNumberedBlockMatrix K = createMatrix (npnts);
            pmf.applyForces (0); // updates distances and normals
            pmf.addPosJacobian (K, 1.0);
            for (int i=0; i<npnts; i++) {
               if (!numericJacobian (Jnum, pmf, parts.get(i), i, true)) {
                  nskipped++;
                  continue;
               }
               ntested++;
               Jerr.sub ((Matrix3d)K.getBlock(i,i), Jnum);
               double err = Jerr.frobeniusNorm()/(Jnum.frobeniusNorm()+1e-8);
               if (err > FD_TOL) {
                  throw new TestException (
                     caseName+" point "+i+": position Jacobian error="+err+
                     "\nK=\n"+K.getBlock(i,i).toString("%12.6f")+
                     "\nKnumeric=\n"+Jnum.toString("%12.6f"));
               }
            }

            // velocity Jacobian, with random velocities
            for (Particle p : parts) {
               Vector3d vel = new Vector3d();
               vel.setRandom();
               p.setVelocity (vel);
            }
            SparseNumberedBlockMatrix D = createMatrix (npnts);
            pmf.applyForces (0);
            pmf.addVelJacobian (D, 1.0);
            for (int i=0; i<npnts; i++) {
               numericJacobian (Jnum, pmf, parts.get(i), i, false);
               Jerr.sub ((Matrix3d)D.getBlock(i,i), Jnum);
               double err = Jerr.frobeniusNorm()/(Jnum.frobeniusNorm()+1e-8);
               if (err > FD_TOL) {
                  throw new TestException (
                     caseName+" point "+i+": velocity Jacobian error="+err+
                     "\nD=\n"+D.getBlock(i,i).toString("%12.6f")+
                     "\nDnumeric=\n"+Jnum.toString("%12.6f"));
               }
            }
         }
      }
      // allow only a small fraction of points to be skipped because they are
      // too close to a feature region boundary
      if (nskipped > 0.02*(nskipped+ntested)) {
         throw new TestException (
            meshName+": "+nskipped+" of "+(nskipped+ntested)+
            " points skipped for being near region boundaries");
      }
   }

   void testBoxJacobians() {
      ArrayList<Point3d> positions = new ArrayList<>();
      for (int i=0; i<20; i++) {
         positions.add (boxPoint (0, /*inside*/true));
         for (int nout=1; nout<=3; nout++) {
            positions.add (boxPoint (nout, /*inside*/false));
         }
      }
      testJacobians (createBoxBody(), positions, "box");
   }

   void testIrregularJacobians() {
      // random points in a shell around the mesh, both inside and outside
      ArrayList<Point3d> positions = new ArrayList<>();
      for (int i=0; i<200; i++) {
         Point3d p = new Point3d();
         p.setRandom();
         p.scale (1.6);
         p.transform (myTMW);
         positions.add (p);
      }
      testJacobians (createIrregularBody(), positions, "irregular");
   }

   /**
    * Checks that addSolveBlocks() sets the active Jacobian flag of the
    * points, whether or not the force is enabled.
    */
   void testActiveJacobian() {
      PointMeshForce pmf = new PointMeshForce (createBoxBody());
      Particle p0 = new Particle (1.0, 0, 0, 0);
      Particle p1 = new Particle (1.0, 1, 0, 0);
      pmf.addPoint (p0);
      pmf.addPoint (p1);
      for (boolean enabled : new boolean[] { true, false }) {
         pmf.setEnabled (enabled);
         p0.setActiveJacobian (false);
         p1.setActiveJacobian (false);
         pmf.addSolveBlocks (createMatrix (2));
         if (!p0.hasActiveJacobian() || !p1.hasActiveJacobian()) {
            throw new TestException (
               "active Jacobian not set, enabled=" + enabled);
         }
      }
   }

   public void test() {
      testBoxForces();
      testBoxJacobians();
      testIrregularJacobians();
      testActiveJacobian();
   }

   public static void main (String[] args) {
      RandomGenerator.setSeed (0x1234);
      PointMeshForceTest tester = new PointMeshForceTest();
      tester.runtest();
   }
}
