/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.mechmodels;

import java.util.ArrayDeque;
import java.util.ArrayList;

import artisynth.core.mechmodels.PointRegionForce.Side;
import artisynth.core.modelbase.ComponentUtils;
import artisynth.core.modelbase.ScanTest;
import artisynth.core.modelbase.TransformGeometryContext;
import maspack.geometry.GeometryTransformer;
import maspack.geometry.BVFeatureQuery;
import maspack.geometry.PolygonalMesh;
import maspack.matrix.AffineTransform3d;
import maspack.matrix.AxisAngle;
import maspack.matrix.Matrix3d;
import maspack.matrix.MatrixNd;
import maspack.matrix.Point3d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.RotationMatrix3d;
import maspack.matrix.Vector3d;
import maspack.matrix.VectorNd;
import maspack.spatialmotion.Twist;
import maspack.spatialmotion.Wrench;
import maspack.util.RandomGenerator;
import maspack.util.TestException;
import maspack.util.UnitTest;

/**
 * Tests the ConfinementRegion subclasses and PointRegionForce.
 */
public class PointRegionForceTest extends UnitTest {

   static final double INF = Double.POSITIVE_INFINITY;

   /**
    * Region configurations to test, with a size for sampling query points.
    */
   static class RegionCase {
      ConfinementRegion region;
      double sampleSize;
      double meshTol;

      RegionCase (ConfinementRegion region, double sampleSize, double tol) {
         this.region = region;
         this.sampleSize = sampleSize;
         this.meshTol = tol;
      }
   }

   ArrayList<RegionCase> createCases() {
      ArrayList<RegionCase> cases = new ArrayList<>();
      BoxRegion box;
      box = new BoxRegion();
      box.setName ("finiteBox");
      box.setXRange (-1, 1);
      box.setYRange (-0.5, 0.7);
      box.setZRange (-0.3, 0.4);
      cases.add (new RegionCase (box, 1.5, 1e-10));

      box = new BoxRegion();
      box.setName ("openBox");
      box.setXRange (-INF, 0.5);
      box.setYRange (-0.5, INF);
      box.setZRange (-INF, INF);
      cases.add (new RegionCase (box, 1.5, 1e-10));

      CylinderRegion cyl;
      cyl = new CylinderRegion();
      cyl.setName ("solidCylinder");
      cyl.setRadiusRange (0, 1);
      cyl.setZRange (-0.5, 0.8);
      cases.add (new RegionCase (cyl, 1.5, 1e-4));

      cyl = new CylinderRegion();
      cyl.setName ("annularWedgeCylinder");
      cyl.setRadiusRange (0.4, 1);
      cyl.setThetaRange (-60, 200);
      cyl.setZRange (-0.5, 0.5);
      cases.add (new RegionCase (cyl, 1.5, 1e-4));

      cyl = new CylinderRegion();
      cyl.setName ("openQuadrantCylinder");
      cyl.setRadiusRange (0, INF);
      cyl.setThetaRange (0, 90);
      cyl.setZRange (0, INF);
      cases.add (new RegionCase (cyl, 1.5, 1e-4));

      SphereRegion sph;
      sph = new SphereRegion();
      sph.setName ("solidSphere");
      sph.setRadiusRange (0, 1);
      cases.add (new RegionCase (sph, 1.5, 1e-4));

      sph = new SphereRegion();
      sph.setName ("shellWedgeSphere");
      sph.setRadiusRange (0.4, 1);
      sph.setThetaRange (-30, 240);
      sph.setPhiRange (20, 130);
      cases.add (new RegionCase (sph, 1.5, 1e-4));

      sph = new SphereRegion();
      sph.setName ("coneSphere");
      sph.setRadiusRange (0, 1);
      sph.setPhiRange (0, 60);
      cases.add (new RegionCase (sph, 1.5, 1e-4));

      sph = new SphereRegion();
      sph.setName ("openOctantSphere");
      sph.setRadiusRange (0, INF);
      sph.setThetaRange (0, 90);
      sph.setPhiRange (0, 90);
      cases.add (new RegionCase (sph, 1.5, 1e-4));

      EllipsoidRegion ell = new EllipsoidRegion ("ellipsoid", 1, 0.7, 0.5);
      cases.add (new RegionCase (ell, 1.5, 5e-4));

      for (RegionCase rc : cases) {
         // large render size and high resolution so that the render mesh
         // can be used to check nearest points
         rc.region.setRenderSize (100);
         rc.region.setRenderResolution (1024);
      }
      return cases;
   }

   Point3d randomPoint (double size) {
      Point3d q = new Point3d();
      q.setRandom();  // components in [-0.5, 0.5]
      q.scale (2*size);
      return q;
   }

   /**
    * Checks nearest boundary points against brute-force distances to the
    * region's (finely tessellated) render mesh.
    */
   void testNearestPoints (RegionCase rc, int npnts) {
      ConfinementRegion region = rc.region;
      PolygonalMesh mesh = region.getRenderMesh().clone();
      mesh.triangulate();
      Point3d c = new Point3d();
      Point3d near = new Point3d();
      for (int i=0; i<npnts; i++) {
         Point3d q = randomPoint (rc.sampleSize);
         double d = region.nearestBoundaryPoint (c, null, q);
         BVFeatureQuery.getNearestFaceToPoint (near, null, mesh, q);
         double dmesh = near.distance (q);
         if (Math.abs (Math.abs(d) - dmesh) > rc.meshTol) {
            throw new TestException (
               region.getName()+": q="+q.toString("%10.6f")+
               ", |d|="+Math.abs(d)+", mesh distance="+dmesh+
               "\nc="+c.toString("%10.6f")+
               "\nmesh near="+near.toString("%10.6f"));
         }
         if (Math.abs (c.distance (q) - Math.abs(d)) > 1e-10) {
            throw new TestException (
               region.getName()+": |c-q| != |d| for q="+q);
         }
         if (Math.abs(d) > rc.meshTol && (d < 0) != region.isInside (q)) {
            throw new TestException (
               region.getName()+": sign of d="+d+
               " inconsistent with isInside() for q="+q);
         }
      }
   }

   /**
    * Checks dc/dq against numerical differentiation, skipping points where
    * c changes discontinuously. Returns the number of points checked.
    */
   int testNearestPointDerivative (RegionCase rc, int npnts) {
      ConfinementRegion region = rc.region;
      double h = 1e-7;
      int nchecked = 0;
      Point3d c = new Point3d();
      Point3d cp = new Point3d();
      Point3d cm = new Point3d();
      Matrix3d dcdq = new Matrix3d();
      Matrix3d dcdqNum = new Matrix3d();
      for (int i=0; i<npnts; i++) {
         Point3d q = randomPoint (rc.sampleSize);
         region.nearestBoundaryPoint (c, dcdq, q);
         boolean jump = false;
         for (int j=0; j<3; j++) {
            Point3d qp = new Point3d (q);
            Point3d qm = new Point3d (q);
            qp.set (j, q.get(j)+h);
            qm.set (j, q.get(j)-h);
            region.nearestBoundaryPoint (cp, null, qp);
            region.nearestBoundaryPoint (cm, null, qm);
            Vector3d col = new Vector3d();
            col.sub (cp, cm);
            if (col.norm() > 100*h) {
               jump = true;
               break;
            }
            col.scale (1/(2*h));
            dcdqNum.setColumn (j, col);
         }
         if (jump) {
            continue;
         }
         nchecked++;
         // dcdq should be symmetric, with q - c in its null space
         Matrix3d T = new Matrix3d();
         T.transpose (dcdq);
         T.sub (dcdq);
         if (T.frobeniusNorm() > 1e-12*Math.max(1,dcdq.frobeniusNorm())) {
            throw new TestException (
               region.getName()+": dcdq not symmetric at q="+q+
               ":\n"+dcdq.toString("%12.8f"));
         }
         Vector3d u = new Vector3d();
         u.sub (q, c);
         Vector3d du = new Vector3d();
         dcdq.mul (du, u);
         if (du.norm() > 1e-10*Math.max(1,u.norm())) {
            throw new TestException (
               region.getName()+": q-c not in null space of dcdq at q="+q);
         }
         Matrix3d D = new Matrix3d();
         D.sub (dcdq, dcdqNum);
         double err = D.frobeniusNorm();
         if (err > 1e-5*Math.max (1, dcdq.frobeniusNorm())) {
            throw new TestException (
               region.getName()+": dcdq mismatch at q="+q.toString("%10.6f")+
               ", c="+c.toString("%10.6f")+"\ncomputed=\n"+
               dcdq.toString("%12.8f")+"\nnumeric=\n"+
               dcdqNum.toString("%12.8f"));
         }
      }
      return nchecked;
   }

   /**
    * Assembles the point force, frame force and frame moment into a
    * 9-vector.
    */
   VectorNd computeForceVector (PointRegionForce prf, Point pnt) {
      Vector3d f = new Vector3d();
      Wrench wr = new Wrench();
      VectorNd fvec = new VectorNd (9);
      if (prf.computeForces (f, wr, pnt)) {
         fvec.setSubVector (0, f);
         fvec.setSubVector (3, wr.f);
         fvec.setSubVector (6, wr.m);
      }
      return fvec;
   }

   /**
    * Computes a numeric position Jacobian, with columns for point position,
    * frame position and frame rotation (in world coordinates). Returns false
    * if the force varies discontinuously.
    */
   boolean computeNumericPosJacobian (
      MatrixNd K, PointRegionForce prf, Point pnt, double h) {
      ConfinementRegion region = prf.getRegion();
      RigidTransform3d TRW0 = new RigidTransform3d (region.getPose());
      Point3d pos0 = new Point3d (pnt.getPosition());
      K.setSize (9, 9);
      for (int j=0; j<9; j++) {
         VectorNd[] fvecs = new VectorNd[2];
         for (int k=0; k<2; k++) {
            double del = (k == 0 ? h : -h);
            if (j < 3) {
               Point3d pos = new Point3d (pos0);
               pos.set (j, pos0.get(j)+del);
               pnt.setPosition (pos);
            }
            else if (j < 6) {
               RigidTransform3d TRW = new RigidTransform3d (TRW0);
               TRW.p.set (j-3, TRW0.p.get(j-3)+del);
               region.setPose (TRW);
            }
            else {
               Vector3d axis = new Vector3d();
               axis.set (j-6, 1);
               RigidTransform3d TRW = new RigidTransform3d (TRW0);
               RotationMatrix3d R = new RotationMatrix3d (
                  new AxisAngle (axis, del));
               TRW.R.mul (R, TRW0.R);
               region.setPose (TRW);
            }
            fvecs[k] = computeForceVector (prf, pnt);
            pnt.setPosition (pos0);
            region.setPose (TRW0);
         }
         VectorNd col = new VectorNd (9);
         col.sub (fvecs[0], fvecs[1]);
         if (col.norm() > 1e4*h*Math.max (1, prf.getStiffness())) {
            return false;
         }
         col.scale (1/(2*h));
         K.setColumn (j, col);
      }
      return true;
   }

   /**
    * Computes a numeric velocity Jacobian, with columns for point velocity,
    * frame velocity and frame angular velocity.
    */
   void computeNumericVelJacobian (
      MatrixNd K, PointRegionForce prf, Point pnt) {
      ConfinementRegion region = prf.getRegion();
      Vector3d vel0 = new Vector3d (pnt.getVelocity());
      Twist tw0 = new Twist (region.getVelocity());
      K.setSize (9, 9);
      double h = 1e-3; // force is linear in velocity
      for (int j=0; j<9; j++) {
         VectorNd[] fvecs = new VectorNd[2];
         for (int k=0; k<2; k++) {
            double del = (k == 0 ? h : -h);
            if (j < 3) {
               Vector3d vel = new Vector3d (vel0);
               vel.set (j, vel0.get(j)+del);
               pnt.setVelocity (vel);
            }
            else {
               Twist tw = new Twist (tw0);
               tw.set (j-3, tw0.get(j-3)+del);
               region.setVelocity (tw);
            }
            fvecs[k] = computeForceVector (prf, pnt);
            pnt.setVelocity (vel0);
            region.setVelocity (tw0);
         }
         VectorNd col = new VectorNd (9);
         col.sub (fvecs[0], fvecs[1]);
         col.scale (1/(2*h));
         K.setColumn (j, col);
      }
   }

   static double diffNorm (MatrixNd A, MatrixNd B) {
      MatrixNd D = new MatrixNd (A);
      D.sub (B);
      return D.frobeniusNorm();
   }

   void testForceJacobians (RegionCase rc, Side side, double exp, int npnts) {
      ConfinementRegion region = rc.region;
      RigidTransform3d TRW = new RigidTransform3d();
      TRW.setRandom();
      region.setPose (TRW);
      Particle pnt = new Particle (1.0, 0, 0, 0);
      PointRegionForce prf = new PointRegionForce ("prf", pnt, region);
      prf.setStiffness (3.0);
      prf.setDamping (0.7);
      prf.setExponent (exp);
      prf.setSide (side);

      boolean symSave = PointRegionForce.mySymmetricJacobian;
      MatrixNd K = new MatrixNd();
      MatrixNd KS = new MatrixNd();
      MatrixNd Knum = new MatrixNd();
      int nchecked = 0;
      double h = 1e-7;
      for (int i=0; i<npnts; i++) {
         Point3d pos = randomPoint (rc.sampleSize);
         pos.transform (TRW);
         pnt.setPosition (pos);
         // zero velocities for the position Jacobian check, since the
         // position dependence of the damping force is not included
         pnt.setVelocity (Vector3d.ZERO);
         region.setVelocity (Twist.ZERO);

         PointRegionForce.mySymmetricJacobian = false;
         boolean active = prf.computePosJacobian (K, pnt);
         PointRegionForce.mySymmetricJacobian = true;
         prf.computePosJacobian (KS, pnt);
         if (!active) {
            continue;
         }
         if (!computeNumericPosJacobian (Knum, prf, pnt, h)) {
            continue;
         }
         nchecked++;
         // non-symmetric Jacobian should match numeric
         double err = diffNorm (K, Knum);
         if (err > 1e-5*Math.max (1, K.frobeniusNorm())) {
            throw new TestException (
               region.getName()+" "+side+": pos Jacobian mismatch, err="+err+
               ", pos="+pos+"\ncomputed=\n"+K.toString("%12.8f")+
               "\nnumeric=\n"+Knum.toString("%12.8f"));
         }
         // symmetric Jacobian should be symmetric
         MatrixNd KST = new MatrixNd();
         KST.transpose (KS);
         if (diffNorm (KST, KS) > 1e-10*KS.frobeniusNorm()) {
            throw new TestException (
               region.getName()+" "+side+": symmetric Jacobian is not "+
               "symmetric:\n"+KS.toString("%12.8f"));
         }
         // velocity Jacobian
         Vector3d vel = new Vector3d();
         vel.setRandom();
         pnt.setVelocity (vel);
         Twist tw = new Twist();
         tw.setRandom();
         region.setVelocity (tw);
         prf.computeVelJacobian (K, pnt);
         computeNumericVelJacobian (Knum, prf, pnt);
         err = diffNorm (K, Knum);
         if (err > 1e-8*Math.max (1, K.frobeniusNorm())) {
            throw new TestException (
               region.getName()+" "+side+": vel Jacobian mismatch, err="+err+
               "\ncomputed=\n"+K.toString("%12.8f")+
               "\nnumeric=\n"+Knum.toString("%12.8f"));
         }
      }
      PointRegionForce.mySymmetricJacobian = symSave;
      if (nchecked < 10) {
         throw new TestException (
            region.getName()+" "+side+": only "+nchecked+
            " points checked for Jacobians");
      }
   }

   /**
    * Simulates a particle bouncing inside a cylinder region attached to a
    * free rigid body, and checks that linear momentum is conserved and the
    * particle remains confined.
    */
   void testSimulation() {
      MechModel mech = new MechModel ("mech");
      mech.setGravity (0, 0, 0);
      double step = 0.001;
      mech.setMaxStepSize (step);

      RigidBody body = RigidBody.createBox ("body", 0.2, 0.2, 0.2, 1000);
      mech.addRigidBody (body);
      CylinderRegion region = new CylinderRegion ("region", 0.5, 1.0);
      region.setPose (new RigidTransform3d (0.1, 0, 0, 0.3, 0.2, 0.1));
      mech.addFrame (region);
      mech.attachFrame (region, body);

      Particle part = new Particle ("part", 1.0, 0.1, 0, 0);
      part.setVelocity (new Vector3d (2.0, 1.0, 0.5));
      mech.addParticle (part);

      PointRegionForce prf = new PointRegionForce ("prf", part, region);
      prf.setStiffness (10000);
      prf.setDamping (1);
      prf.setExponent (1.5);
      mech.addForceEffector (prf);

      mech.initialize (0);
      if (region.getSolveIndex() == -1) {
         throw new TestException ("attached region has no solve index");
      }
      Vector3d mom0 = new Vector3d();
      mom0.scale (part.getMass(), part.getVelocity());
      mom0.scaledAdd (body.getMass(), body.getVelocity().v);

      double tend = 2.0;
      int nsteps = (int)Math.round (tend/step);
      double maxd = Double.NEGATIVE_INFINITY;
      for (int k=0; k<nsteps; k++) {
         double t0 = k*step;
         double t1 = t0 + step;
         mech.preadvance (t0, t1, /*flags=*/0);
         mech.advance (t0, t1, /*flags=*/0);
         maxd = Math.max (maxd, region.distance (part.getPosition()));
      }
      Vector3d mom = new Vector3d();
      mom.scale (part.getMass(), part.getVelocity());
      // box center of mass is at the body frame origin
      Vector3d vcom = new Vector3d (body.getVelocity().v);
      mom.scaledAdd (body.getMass(), vcom);
      if (!mom.epsilonEquals (mom0, 1e-8*mom0.norm())) {
         throw new TestException (
            "momentum not conserved: initial="+mom0+", final="+mom);
      }
      if (maxd <= 0 || maxd > 0.05) {
         throw new TestException (
            "unexpected maximum penetration "+maxd);
      }
   }

   /**
    * Tests scanning and writing a MechModel containing each region type and
    * a force referencing them.
    */
   void testScanAndWrite() {
      MechModel mech = new MechModel ("mech");
      RigidBody body = RigidBody.createBox ("body", 0.2, 0.2, 0.2, 1000);
      mech.addRigidBody (body);
      Particle p0 = new Particle ("p0", 1.0, 0.1, 0, 0);
      Particle p1 = new Particle ("p1", 1.0, 0, 0.1, 0);
      mech.addParticle (p0);
      mech.addParticle (p1);
      for (RegionCase rc : createCases()) {
         rc.region.setPose (new RigidTransform3d (0.1, 0.2, 0.3, 0.1, 0, 0));
         rc.region.setRenderSize (-1);
         mech.addFrame (rc.region);
         PointRegionForce prf = new PointRegionForce (
            rc.region.getName()+"Force", rc.region);
         prf.addPoint (p0);
         prf.addPoint (p1);
         prf.setExponent (2.5);
         prf.setSide (Side.SURFACE);
         mech.addForceEffector (prf);
      }
      mech.attachFrame (mech.frames().get(0), body);
      ScanTest.testScanAndWrite (mech, null, "%g");
   }

   void checkSizeParams (
      ConfinementRegion region, double[] chk, String msg) {
      double[] params = region.getSizeParams();
      for (int i=0; i<chk.length; i++) {
         if (Math.abs (params[i]-chk[i]) > 1e-12*Math.max(1,Math.abs(chk[i]))) {
            throw new TestException (
               region.getName()+" "+msg+": size params are "+
               new VectorNd(params)+", expected "+new VectorNd(chk));
         }
      }
   }

   /**
    * Tests transformGeometry with a scaling that is diag(2,3,4) in the
    * region's local coordinates, followed by an undo.
    */
   void testTransformGeometry (ConfinementRegion region, double[] scales) {
      RigidTransform3d TRW = new RigidTransform3d();
      TRW.setRandom();
      region.setPose (TRW);
      double[] params0 = region.getSizeParams();
      int nsize = params0.length/scales.length;
      double[] chk = new double[params0.length];
      for (int i=0; i<params0.length; i++) {
         chk[i] = params0[i]*scales[i/nsize];
      }
      Matrix3d D = new Matrix3d();
      D.setDiagonal (2, 3, 4);
      AffineTransform3d X = new AffineTransform3d();
      X.A.mul (TRW.R, D);
      X.A.mulTranspose (TRW.R);
      X.p.set (0.1, 0.2, 0.3);
      GeometryTransformer gtr = GeometryTransformer.create (X);
      gtr.setUndoState (GeometryTransformer.UndoState.SAVING);
      TransformGeometryContext.transform (region, gtr, 0);
      checkSizeParams (region, chk, "after scaling");
      Point3d pchk = new Point3d (TRW.p);
      pchk.transform (X);
      if (!region.getPose().p.epsilonEquals (pchk, 1e-12)) {
         throw new TestException (
            region.getName()+": origin is "+region.getPose().p+
            ", expected "+pchk);
      }
      if (!region.getPose().R.epsilonEquals (TRW.R, 1e-12)) {
         throw new TestException (
            region.getName()+": orientation changed by scaling");
      }
      gtr.setUndoState (GeometryTransformer.UndoState.RESTORING);
      TransformGeometryContext.transform (region, gtr, 0);
      checkSizeParams (region, params0, "after undo");
      if (!region.getPose().epsilonEquals (TRW, 1e-12)) {
         throw new TestException (region.getName()+": pose not restored");
      }
   }

   void testTransformGeometry() {
      BoxRegion box = new BoxRegion ("box", 1, 2, 3);
      // box params are lo[3], hi[3], so scales repeat
      testTransformGeometry (box, new double[] {2, 3, 4, 2, 3, 4});
      CylinderRegion cyl = new CylinderRegion ("cylinder", 1, 2);
      cyl.setRadiusRange (0.5, 1);
      double sxy = Math.sqrt (6);
      testTransformGeometry (cyl, new double[] {sxy, sxy, 4, 4});
      SphereRegion sph = new SphereRegion ("sphere", 1);
      sph.setRadiusRange (0.5, 1);
      testTransformGeometry (sph, new double[] {Math.cbrt(24)});
      EllipsoidRegion ell = new EllipsoidRegion ("ellipsoid", 1, 2, 3);
      testTransformGeometry (ell, new double[] {2, 3, 4});
   }

   /**
    * Checks that points are soft references: deleting a point removes it from
    * the force, and undo restores it.
    */
   void testPointDeletion() {
      MechModel mech = new MechModel ("mech");
      SphereRegion region = new SphereRegion ("region", 1);
      mech.addFrame (region);
      Particle p0 = new Particle ("p0", 1, 0, 0, 0);
      Particle p1 = new Particle ("p1", 1, 0.1, 0, 0);
      Particle p2 = new Particle ("p2", 1, 0.2, 0, 0);
      mech.addParticle (p0);
      mech.addParticle (p1);
      mech.addParticle (p2);
      PointRegionForce prf = new PointRegionForce ("force", region);
      prf.addPoint (p0);
      prf.addPoint (p1);
      prf.addPoint (p2);
      mech.addForceEffector (prf);

      // deleting a point should leave the force in place
      ComponentUtils.deleteComponentAndDependencies (p0);
      if (prf.getParent() == null) {
         throw new TestException ("force deleted along with its point");
      }
      checkPoints (prf, p1, p2);

      // remove p1 by hand, then undo
      mech.particles().remove (p1);
      ArrayDeque<Object> undoInfo = new ArrayDeque<>();
      prf.updateReferences (/*undo=*/false, undoInfo);
      checkPoints (prf, p2);
      mech.particles().add (p1);
      prf.updateReferences (/*undo=*/true, undoInfo);
      checkPoints (prf, p1, p2);
   }

   void checkPoints (PointRegionForce prf, Point... pnts) {
      ArrayList<Point> chk = new ArrayList<>();
      for (Point p : pnts) {
         chk.add (p);
      }
      if (!prf.getPoints().equals (chk)) {
         throw new TestException (
            "points are "+prf.getPoints()+", expected "+chk);
      }
   }

   /**
    * Computes the point forces and region wrenches for a set of points.
     */
   int computeForces (
      ArrayList<Vector3d> fs, ArrayList<Wrench> wrs,
      PointRegionForce prf, Particle pnt, ArrayList<Point3d> poss,
      ArrayList<Vector3d> vels) {
      fs.clear();
      wrs.clear();
      int nactive = 0;
      for (int i=0; i<poss.size(); i++) {
         pnt.setPosition (poss.get(i));
         pnt.setVelocity (vels.get(i));
         Vector3d f = new Vector3d();
         Wrench wr = new Wrench();
         if (prf.computeForces (f, wr, pnt)) {
            nactive++;
         }
         fs.add (f);
         wrs.add (wr);
      }
      return nactive;
   }

   void checkScaledForces (
      String msg, ArrayList<Vector3d> fs0, ArrayList<Wrench> wrs0,
      ArrayList<Vector3d> fs1, ArrayList<Wrench> wrs1,
      double fscale, double mscale) {
      for (int i=0; i<fs0.size(); i++) {
         Vector3d fchk = new Vector3d();
         fchk.scale (fscale, fs0.get(i));
         double tol = 1e-10*Math.max (1, fchk.norm());
         if (!fs1.get(i).epsilonEquals (fchk, tol)) {
            throw new TestException (
               msg+": point force is "+fs1.get(i)+", expected "+fchk);
         }
         Wrench wchk = new Wrench();
         wchk.f.scale (fscale, wrs0.get(i).f);
         wchk.m.scale (mscale, wrs0.get(i).m);
         tol = 1e-10*Math.max (1, wchk.norm());
         if (!wrs1.get(i).epsilonEquals (wchk, tol)) {
            throw new TestException (
               msg+": region wrench is "+wrs1.get(i)+", expected "+wchk);
         }
      }
   }

   /**
    * Checks scaleDistance() and scaleMass() for a region and its force: size
    * parameters and renderSize should scale with distance, and the forces
    * computed after scaling the region, point and force together should scale
    * by s (point force and wrench force) and s^2 (wrench moment) for
    * distance, and by s for mass.
    */
   void testScaling (ConfinementRegion region, Side side) {
      double s = 2.5;
      RigidTransform3d TRW = new RigidTransform3d();
      TRW.setRandom();
      region.setPose (TRW);
      Twist tw = new Twist();
      tw.setRandom();
      region.setVelocity (tw);
      region.setRenderSize (1.5);
      Particle pnt = new Particle (1.0, 0, 0, 0);
      PointRegionForce prf = new PointRegionForce (pnt, region);
      prf.setStiffness (3.0);
      prf.setDamping (0.7);
      prf.setExponent (1.7);
      prf.setSide (side);

      ArrayList<Point3d> poss = new ArrayList<>();
      ArrayList<Vector3d> vels = new ArrayList<>();
      for (int i=0; i<400; i++) {
         Point3d pos = randomPoint (1.5);
         pos.transform (TRW);
         poss.add (pos);
         Vector3d vel = new Vector3d();
         vel.setRandom();
         vels.add (vel);
      }
      ArrayList<Vector3d> fs0 = new ArrayList<>();
      ArrayList<Wrench> wrs0 = new ArrayList<>();
      ArrayList<Vector3d> fs1 = new ArrayList<>();
      ArrayList<Wrench> wrs1 = new ArrayList<>();
      int nactive = computeForces (fs0, wrs0, prf, pnt, poss, vels);
      if (nactive < 10) {
         throw new TestException (
            region.getName()+" "+side+": only "+nactive+
            " active points for scaling test");
      }

      // scale distance
      double[] chk = region.getSizeParams();
      for (int i=0; i<chk.length; i++) {
         chk[i] *= s;
      }
      region.scaleDistance (s);
      pnt.scaleDistance (s);
      prf.scaleDistance (s);
      checkSizeParams (region, chk, "after scaleDistance");
      if (Math.abs (region.getRenderSize()-1.5*s) > 1e-12) {
         throw new TestException (
            region.getName()+": renderSize is "+region.getRenderSize()+
            ", expected "+1.5*s);
      }
      if (!region.getPose().R.epsilonEquals (TRW.R, 1e-12)) {
         throw new TestException (
            region.getName()+": orientation changed by scaleDistance");
      }
      for (int i=0; i<poss.size(); i++) {
         poss.get(i).scale (s);
         vels.get(i).scale (s);
      }
      computeForces (fs1, wrs1, prf, pnt, poss, vels);
      checkScaledForces (
         region.getName()+" "+side+" scaleDistance",
         fs0, wrs0, fs1, wrs1, s, s*s);

      // scale mass
      region.scaleMass (s);
      pnt.scaleMass (s);
      prf.scaleMass (s);
      computeForces (fs0, wrs0, prf, pnt, poss, vels);
      checkScaledForces (
         region.getName()+" "+side+" scaleMass",
         fs1, wrs1, fs0, wrs0, s, s);

      // automatic render size should be unaffected by scaling
      region.setRenderSize (-1);
      region.scaleDistance (s);
      if (region.getRenderSize() != -1) {
         throw new TestException (
            region.getName()+": automatic renderSize changed by scaling");
      }
   }

   void testScaling() {
      for (Side side : Side.values()) {
         BoxRegion box = new BoxRegion ("box", 1, 2, 3);
         box.setZRange (-1.5, Double.POSITIVE_INFINITY);
         testScaling (box, side);
         CylinderRegion cyl = new CylinderRegion ("cylinder", 1, 2);
         cyl.setRadiusRange (0.5, 1);
         cyl.setThetaRange (-90, 120);
         testScaling (cyl, side);
         SphereRegion sph = new SphereRegion ("sphere", 1);
         sph.setRadiusRange (0.5, 1);
         sph.setPhiRange (30, 120);
         testScaling (sph, side);
         EllipsoidRegion ell = new EllipsoidRegion ("ellipsoid", 1, 2, 3);
         testScaling (ell, side);
      }
   }

   public void test() {
      RandomGenerator.setSeed (0x1234);
      // effectively disable curvature clamping, so that derivatives can be
      // checked numerically
      double clampSave = ConfinementRegion.CURVATURE_CLAMP;
      ConfinementRegion.CURVATURE_CLAMP = 1e-10;
      for (RegionCase rc : createCases()) {
         testNearestPoints (rc, 1000);
         int nchk = testNearestPointDerivative (rc, 1000);
         if (nchk < 500) {
            throw new TestException (
               rc.region.getName()+": only "+nchk+
               " points checked for dcdq");
         }
         for (Side side : Side.values()) {
            testForceJacobians (rc, side, 1.0, 300);
            testForceJacobians (rc, side, 1.7, 300);
         }
      }
      ConfinementRegion.CURVATURE_CLAMP = clampSave;
      testSimulation();
      testScanAndWrite();
      testTransformGeometry();
      testPointDeletion();
      testScaling();
   }

   public static void main (String[] args) {
      PointRegionForceTest tester = new PointRegionForceTest();
      tester.runtest();
   }
}
