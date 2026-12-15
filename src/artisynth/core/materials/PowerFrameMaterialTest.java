package artisynth.core.materials;

import artisynth.core.materials.PowerFrameMaterial.DeadbandBoundary;
import maspack.matrix.AxisAngle;
import maspack.matrix.Matrix3d;
import maspack.matrix.Matrix6d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.RotationMatrix3d;
import maspack.matrix.Vector3d;
import maspack.matrix.Vector3i;
import maspack.spatialmotion.Twist;
import maspack.spatialmotion.Wrench;
import maspack.util.RandomGenerator;
import maspack.util.TestException;
import maspack.util.UnitTest;

/**
 * Tests the translational and rotational deadband behavior of
 * PowerFrameMaterial.
 */
public class PowerFrameMaterialTest extends UnitTest {

   static final double TWO_PI = 2*Math.PI;

   double rand (double lo, double hi) {
      return RandomGenerator.nextDouble (lo, hi);
   }

   Vector3d computeForce (PowerFrameMaterial mat, Vector3d p) {
      Wrench wr = new Wrench();
      RigidTransform3d X = new RigidTransform3d();
      X.p.set (p);
      mat.computeF (wr, X, Twist.ZERO, null);
      return new Vector3d (wr.f);
   }

   Matrix3d computeStiffness (PowerFrameMaterial mat, Vector3d p) {
      Matrix6d Jq = new Matrix6d();
      RigidTransform3d X = new RigidTransform3d();
      X.p.set (p);
      mat.computeDFdq (Jq, X, Twist.ZERO, null, false);
      Matrix3d J = new Matrix3d();
      Jq.getSubMatrix00 (J);
      return J;
   }

   double oldPower (double d, int n) {
      return Math.signum(d)*Math.pow (Math.abs(d), n);
   }

   double oldDeadband (double x, double lo, double up) {
      return x > up ? x-up : (x < lo ? x-lo : 0);
   }

   /**
    * Checks that CARTESIAN reproduces the original component-wise behavior.
    */
   void testCartesian() {
      PowerFrameMaterial mat = new PowerFrameMaterial();
      for (int i=0; i<200; i++) {
         Vector3d k = new Vector3d (rand(1,10), rand(1,10), rand(1,10));
         Vector3i n = new Vector3i (
            RandomGenerator.nextInt(1,3), RandomGenerator.nextInt(1,3),
            RandomGenerator.nextInt(1,3));
         Vector3d up = new Vector3d (rand(0,0.3), rand(0,0.3), rand(0,0.3));
         Vector3d lo = new Vector3d (rand(-0.3,0), rand(-0.3,0), rand(-0.3,0));
         mat.setStiffness (k);
         mat.setExponents (n);
         mat.setUpperDeadband (up);
         mat.setLowerDeadband (lo);
         Vector3d p = new Vector3d (rand(-1,1), rand(-1,1), rand(-1,1));
         Vector3d fchk = new Vector3d();
         for (int j=0; j<3; j++) {
            fchk.set (j, k.get(j)*oldPower (
                         oldDeadband (p.get(j), lo.get(j), up.get(j)),
                         n.get(j)));
         }
         checkEquals ("cartesian force", computeForce (mat, p), fchk, 1e-12);
      }
   }

   /**
    * Returns true if q lies within the curvilinear deadband region of mat,
    * to within tolerance tol.
    */
   boolean inRegion (PowerFrameMaterial mat, Vector3d q, double tol) {
      Vector3d lo = mat.getLowerDeadband();
      Vector3d up = mat.getUpperDeadband();
      double rl = Math.max (lo.x, 0);
      double ru = Math.max (up.x, 0);
      double aw = up.y - lo.y;
      double rho = Math.sqrt (q.x*q.x + q.y*q.y);
      boolean spherical =
         (mat.getDeadbandBoundary() == DeadbandBoundary.SPHERICAL);
      double r = spherical ? q.norm() : rho;
      if (r < rl-tol || r > ru+tol) {
         return false;
      }
      if (spherical) {
         double phil = Math.min (Math.max (lo.z, 0), Math.PI);
         double phiu = Math.min (Math.max (up.z, 0), Math.PI);
         // check angular constraint using the arc distance to the cone
         double phi = Math.atan2 (rho, q.z);
         if (r*Math.sin(Math.max(0, phil-phi)) > tol ||
             r*Math.sin(Math.max(0, phi-phiu)) > tol) {
            return false;
         }
      }
      else {
         if (q.z < lo.z-tol || q.z > up.z+tol) {
            return false;
         }
      }
      if (aw < TWO_PI && rho > tol) {
         double off = Math.atan2 (q.y, q.x) - lo.y;
         off -= TWO_PI*Math.floor (off/TWO_PI);
         if (off > aw) {
            // distance to nearest wedge boundary
            double ang = Math.min (off-aw, TWO_PI-off);
            if (rho*Math.sin(Math.min(ang,Math.PI/2)) > tol) {
               return false;
            }
         }
      }
      return true;
   }

   /**
    * Brute-force minimum distance from p to a grid of points in the
    * deadband region.
    */
   double gridMinDistance (PowerFrameMaterial mat, Vector3d p, int res) {
      Vector3d lo = mat.getLowerDeadband();
      Vector3d up = mat.getUpperDeadband();
      double rl = Math.max (lo.x, 0);
      double ru = Math.max (up.x, 0);
      double tl = lo.y;
      double tu = Math.min (up.y, lo.y + TWO_PI);
      boolean spherical =
         (mat.getDeadbandBoundary() == DeadbandBoundary.SPHERICAL);
      double cl, cu;
      if (spherical) {
         cl = Math.min (Math.max (lo.z, 0), Math.PI);
         cu = Math.min (Math.max (up.z, 0), Math.PI);
      }
      else {
         cl = lo.z;
         cu = up.z;
      }
      double min = Double.POSITIVE_INFINITY;
      Vector3d q = new Vector3d();
      for (int i=0; i<=res; i++) {
         double r = rl + (ru-rl)*i/(double)res;
         for (int j=0; j<=res; j++) {
            double the = tl + (tu-tl)*j/(double)res;
            for (int k=0; k<=res; k++) {
               double c = cl + (cu-cl)*k/(double)res;
               if (spherical) {
                  q.set (r*Math.sin(c)*Math.cos(the),
                         r*Math.sin(c)*Math.sin(the),
                         r*Math.cos(c));
               }
               else {
                  q.set (r*Math.cos(the), r*Math.sin(the), c);
               }
               min = Math.min (min, q.distance (p));
            }
         }
      }
      return min;
   }

   void setRandomLimits (PowerFrameMaterial mat, boolean spherical) {
      double r0 = rand (-0.2, 0.5);
      double r1 = r0 + rand (0, 0.6);
      if (RandomGenerator.nextInt(0,4) == 0) {
         r0 = rand (-0.2, 0); // no inner cylinder or sphere
      }
      double t0 = rand (-4, 4);
      double t1 = t0;
      switch (RandomGenerator.nextInt (0,3)) {
         case 0: t1 = t0 + rand (0, Math.PI); break; // convex wedge
         case 1: t1 = t0 + rand (Math.PI, TWO_PI); break; // non-convex
         case 2: t1 = t0 + 7; break; // full
         default: break; // half-plane
      }
      double c0, c1;
      if (spherical) {
         c0 = rand (-0.2, 2.5);
         c1 = c0 + rand (0, 2.0);
      }
      else {
         c0 = rand (-0.5, 0.3);
         c1 = c0 + rand (0, 0.6);
      }
      mat.setUpperDeadband (r1, t1, c1);
      mat.setLowerDeadband (r0, t0, c0);
   }

   /**
    * Checks, for unit stiffnesses and exponents, that the force equals the
    * displacement to a point in the deadband region that is no farther
    * than any point on a brute-force grid.
    */
   void testProjection (DeadbandBoundary type) {
      PowerFrameMaterial mat = new PowerFrameMaterial (1, 1, 0, 1, 0, 0);
      mat.setDeadbandBoundary (type);
      boolean spherical = (type == DeadbandBoundary.SPHERICAL);
      for (int i=0; i<300; i++) {
         setRandomLimits (mat, spherical);
         Vector3d p = new Vector3d (rand(-1,1), rand(-1,1), rand(-1,1));
         Vector3d del = computeForce (mat, p);
         Vector3d q = new Vector3d();
         q.sub (p, del);
         if (!inRegion (mat, q, 1e-10)) {
            throw new TestException (
               type+": projected point "+q.toString("%12.8f")+
               " not in region for p="+p.toString("%12.8f")+
               "\nlower=" + mat.getLowerDeadband() +
               " upper=" + mat.getUpperDeadband());
         }
         double gmin = gridMinDistance (mat, p, 30);
         if (del.norm() > gmin + 1e-12) {
            throw new TestException (
               type+": distance "+del.norm()+" exceeds grid min "+gmin+
               " for p="+p.toString("%12.8f")+
               "\nlower=" + mat.getLowerDeadband() +
               " upper=" + mat.getUpperDeadband());
         }
      }
   }

   /**
    * Checks the translational stiffness against numeric differentiation,
    * using anisotropic stiffnesses and random exponents.
    */
   void testStiffness (DeadbandBoundary type) {
      PowerFrameMaterial mat = new PowerFrameMaterial ();
      mat.setDeadbandBoundary (type);
      boolean spherical = (type == DeadbandBoundary.SPHERICAL);
      double h = 1e-7;
      // disable stiffness clamping so that exact derivatives can be checked
      double saveRatio = PowerFrameMaterial.RADIAL_CLAMP_RATIO;
      PowerFrameMaterial.RADIAL_CLAMP_RATIO = 0;
      for (int i=0; i<1000; i++) {
         setRandomLimits (mat, spherical);
         mat.setStiffness (rand(1,10), rand(1,10), rand(1,10));
         mat.setExponents (
            RandomGenerator.nextInt(1,3), RandomGenerator.nextInt(1,3),
            RandomGenerator.nextInt(1,3));
         Vector3d p = new Vector3d (rand(-1,1), rand(-1,1), rand(-1,1));
         // skip points very close to the z axis or origin, where the
         // stiffness may be singular
         double rho = Math.sqrt (p.x*p.x + p.y*p.y);
         if (rho < 0.01 || p.norm() < 0.01) {
            continue;
         }
         Matrix3d J = computeStiffness (mat, p);
         Matrix3d JN = new Matrix3d();
         for (int j=0; j<3; j++) {
            Vector3d pp = new Vector3d (p);
            Vector3d pm = new Vector3d (p);
            pp.set (j, p.get(j)+h);
            pm.set (j, p.get(j)-h);
            Vector3d df = computeForce (mat, pp);
            df.sub (computeForce (mat, pm));
            df.scale (1/(2*h));
            JN.setColumn (j, df);
         }
         double mag = Math.max (1.0, JN.frobeniusNorm());
         Matrix3d E = new Matrix3d();
         E.sub (J, JN);
         double err = E.frobeniusNorm()/mag;
         if (err > 1e-5) {
            System.out.println (
               type+": p=" + p.toString("%12.8f") +
               " err=" + err +
               "\nlower=" + mat.getLowerDeadband() +
               " upper=" + mat.getUpperDeadband() +
               "\nJ=\n" + J.toString("%12.6f") +
               "\nJN=\n" + JN.toString("%12.6f"));
            PowerFrameMaterial.RADIAL_CLAMP_RATIO = saveRatio;
            throw new TestException (type+": stiffness error " + err);
         }
      }
      PowerFrameMaterial.RADIAL_CLAMP_RATIO = saveRatio;
   }

   /**
    * Checks that empty bands (lower &gt; upper) give the same forces and
    * stiffnesses as bands collapsed to the midpoint of their limits.
    */
   void testEmptyBands () {
      PowerFrameMaterial matE = new PowerFrameMaterial();
      PowerFrameMaterial matM = new PowerFrameMaterial();
      for (DeadbandBoundary type : DeadbandBoundary.values()) {
         matE.setDeadbandBoundary (type);
         matM.setDeadbandBoundary (type);
         for (int i=0; i<100; i++) {
            Vector3d k = new Vector3d (rand(1,10), rand(1,10), rand(1,10));
            Vector3i n = new Vector3i (
               RandomGenerator.nextInt(1,3), RandomGenerator.nextInt(1,3),
               RandomGenerator.nextInt(1,3));
            matE.setStiffness (k);
            matM.setStiffness (k);
            matE.setExponents (n);
            matM.setExponents (n);
            Vector3d lo = new Vector3d (rand(-1,1), rand(-4,4), rand(-1,3));
            Vector3d up = new Vector3d (rand(-1,1), rand(-4,4), rand(-1,3));
            matE.setLowerDeadband (lo);
            matE.setUpperDeadband (up);
            checkEquals ("lower deadband", matE.getLowerDeadband(), lo, 0);
            checkEquals ("upper deadband", matE.getUpperDeadband(), up, 0);
            Vector3d loM = new Vector3d (lo);
            Vector3d upM = new Vector3d (up);
            for (int j=0; j<3; j++) {
               if (lo.get(j) > up.get(j)) {
                  double mid = (lo.get(j)+up.get(j))/2;
                  loM.set (j, mid);
                  upM.set (j, mid);
               }
            }
            matM.setLowerDeadband (loM);
            matM.setUpperDeadband (upM);
            Vector3d p = new Vector3d (rand(-1,1), rand(-1,1), rand(-1,1));
            checkEquals (
               type+" empty band force",
               computeForce (matE, p), computeForce (matM, p), 0);
            checkEquals (
               type+" empty band stiffness",
               computeStiffness (matE, p), computeStiffness (matM, p), 0);
         }
      }
   }

   Vector3d computeMoment (PowerFrameMaterial mat, RotationMatrix3d R) {
      Wrench wr = new Wrench();
      RigidTransform3d X = new RigidTransform3d();
      X.R.set (R);
      mat.computeF (wr, X, Twist.ZERO, null);
      return new Vector3d (wr.m);
   }

   Matrix3d computeRotaryStiffness (PowerFrameMaterial mat, RotationMatrix3d R) {
      Matrix6d Jq = new Matrix6d();
      RigidTransform3d X = new RigidTransform3d();
      X.R.set (R);
      mat.computeDFdq (Jq, X, Twist.ZERO, null, false);
      Matrix3d J = new Matrix3d();
      Jq.getSubMatrix33 (J);
      return J;
   }

   /**
    * Returns the rotation formed by rotating R by h about axis j of the
    * base frame.
    */
   RotationMatrix3d perturbRotation (RotationMatrix3d R, int j, double h) {
      Vector3d axis = new Vector3d();
      axis.set (j, 1);
      RotationMatrix3d RP = new RotationMatrix3d (new AxisAngle (axis, h));
      RP.mul (R);
      return RP;
   }

   /**
    * Potential energy for the rotary force law, in terms of the x-y-z angles
    * of R, with effective (collapsed) limits lo and up.
    */
   double rotaryEnergy (
      RotationMatrix3d R, Vector3d k, Vector3i n, Vector3d lo, Vector3d up) {
      double[] angs = new double[3];
      R.getXyz (angs);
      double U = 0;
      for (int i=0; i<3; i++) {
         double x = oldDeadband (angs[i], lo.get(i), up.get(i));
         U += k.get(i)*Math.pow (Math.abs(x), n.get(i)+1)/(n.get(i)+1);
      }
      return U;
   }

   /**
    * Checks the rotational forces and stiffness for random stiffnesses,
    * exponents and deadband limits, including limits that exclude 0 and
    * empty bands (lower &gt; upper), which should collapse to the midpoint.
    */
   void testRotary () {
      PowerFrameMaterial mat = new PowerFrameMaterial();
      double h = 1e-6;
      for (int i=0; i<500; i++) {
         Vector3d k = new Vector3d (rand(1,10), rand(1,10), rand(1,10));
         Vector3i n = new Vector3i (
            RandomGenerator.nextInt(1,3), RandomGenerator.nextInt(1,3),
            RandomGenerator.nextInt(1,3));
         Vector3d lo = new Vector3d (rand(-1,1), rand(-1,1), rand(-1,1));
         Vector3d up = new Vector3d (rand(-1,1), rand(-1,1), rand(-1,1));
         mat.setRotaryStiffness (k);
         mat.setRotaryExponents (n);
         mat.setLowerRotaryDeadband (lo);
         mat.setUpperRotaryDeadband (up);
         checkEquals ("lower rotary deadband",
                      mat.getLowerRotaryDeadband(), lo, 0);
         checkEquals ("upper rotary deadband",
                      mat.getUpperRotaryDeadband(), up, 0);
         // effective limits, with empty bands collapsed to the midpoint
         Vector3d loM = new Vector3d (lo);
         Vector3d upM = new Vector3d (up);
         for (int j=0; j<3; j++) {
            if (lo.get(j) > up.get(j)) {
               double mid = (lo.get(j)+up.get(j))/2;
               loM.set (j, mid);
               upM.set (j, mid);
            }
         }
         double[] angs = new double[] {
            rand(-2.5,2.5), rand(-1.2,1.2), rand(-2.5,2.5) };
         RotationMatrix3d R = new RotationMatrix3d();
         R.setXyzAngles (angs[0], angs[1], angs[2]);
         R.getXyz (angs);
         Vector3d m = computeMoment (mat, R);

         // moment should equal the coupling matrix times the nominal moment
         double sx = Math.sin(angs[0]), cx = Math.cos(angs[0]);
         double sy = Math.sin(angs[1]), cy = Math.cos(angs[1]);
         Matrix3d C = new Matrix3d (
            1, 0, 0,
            sy*sx/cy, cx, -sx/cy,
            -sy*cx/cy, sx, cx/cy);
         Vector3d tau = new Vector3d();
         for (int j=0; j<3; j++) {
            tau.set (j, k.get(j)*oldPower (
                        oldDeadband (angs[j], loM.get(j), upM.get(j)),
                        n.get(j)));
         }
         Vector3d mchk = new Vector3d();
         C.mul (mchk, tau);
         double mag = Math.max (1.0, mchk.norm());
         checkEquals ("rotary moment", m, mchk, 1e-12*mag);

         // moment should equal the energy gradient with respect to
         // rotations about the base frame axes
         Vector3d grad = new Vector3d();
         for (int j=0; j<3; j++) {
            grad.set (j, (rotaryEnergy (perturbRotation (R, j, h), k, n, loM, upM)-
                          rotaryEnergy (perturbRotation (R, j,-h), k, n, loM, upM))
                      /(2*h));
         }
         checkEquals ("rotary moment vs energy gradient", m, grad, 1e-6*mag);

         // stiffness vs. numeric differentiation, skipping angles near the
         // limits where the force law is not smooth
         boolean nearLimit = false;
         for (int j=0; j<3; j++) {
            if (Math.abs (angs[j]-loM.get(j)) < 1e-4 ||
                Math.abs (angs[j]-upM.get(j)) < 1e-4) {
               nearLimit = true;
            }
         }
         if (!nearLimit) {
            Matrix3d J = computeRotaryStiffness (mat, R);
            Matrix3d JN = new Matrix3d();
            for (int j=0; j<3; j++) {
               Vector3d dm = computeMoment (mat, perturbRotation (R, j, h));
               dm.sub (computeMoment (mat, perturbRotation (R, j, -h)));
               dm.scale (1/(2*h));
               JN.setColumn (j, dm);
            }
            double jmag = Math.max (1.0, JN.frobeniusNorm());
            checkEquals ("rotary stiffness", J, JN, 1e-5*jmag);
         }
      }
      // exponents of 0 should be rejected
      try {
         mat.setRotaryExponents (1, 0, 1);
         throw new TestException ("rotary exponent of 0 not rejected");
      }
      catch (IllegalArgumentException e) {
         // expected
      }
   }

   public void test() {
      testRotary();
      testCartesian();
      testEmptyBands();
      testProjection (DeadbandBoundary.CYLINDRICAL);
      testProjection (DeadbandBoundary.SPHERICAL);
      testStiffness (DeadbandBoundary.CYLINDRICAL);
      testStiffness (DeadbandBoundary.SPHERICAL);
   }

   public static void main (String[] args) {
      RandomGenerator.setSeed (0x1234);
      PowerFrameMaterialTest tester = new PowerFrameMaterialTest();
      tester.runtest();
   }
}
