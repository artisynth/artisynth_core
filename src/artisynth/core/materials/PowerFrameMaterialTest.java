package artisynth.core.materials;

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
    * Checks the translational forces and stiffness against the
    * component-wise force law.
    */
   void testTranslational() {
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
         checkEquals ("translational force", computeForce (mat, p), fchk, 1e-12);
         Matrix3d Jchk = new Matrix3d();
         for (int j=0; j<3; j++) {
            double d = oldDeadband (p.get(j), lo.get(j), up.get(j));
            if (d != 0) {
               Jchk.set (j, j, k.get(j)*n.get(j)*
                         Math.pow (Math.abs(d), n.get(j)-1));
            }
         }
         checkEquals (
            "translational stiffness", computeStiffness (mat, p), Jchk, 1e-12);
      }
   }

   /**
    * Checks that empty bands (lower &gt; upper) give the same forces and
    * stiffnesses as bands collapsed to the midpoint of their limits.
    */
   void testEmptyBands () {
      PowerFrameMaterial matE = new PowerFrameMaterial();
      PowerFrameMaterial matM = new PowerFrameMaterial();
      for (int i=0; i<100; i++) {
         Vector3d k = new Vector3d (rand(1,10), rand(1,10), rand(1,10));
         Vector3i n = new Vector3i (
            RandomGenerator.nextInt(1,3), RandomGenerator.nextInt(1,3),
            RandomGenerator.nextInt(1,3));
         matE.setStiffness (k);
         matM.setStiffness (k);
         matE.setExponents (n);
         matM.setExponents (n);
         Vector3d lo = new Vector3d (rand(-1,1), rand(-1,1), rand(-1,1));
         Vector3d up = new Vector3d (rand(-1,1), rand(-1,1), rand(-1,1));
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
            "empty band force",
            computeForce (matE, p), computeForce (matM, p), 0);
         checkEquals (
            "empty band stiffness",
            computeStiffness (matE, p), computeStiffness (matM, p), 0);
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
      testTranslational();
      testEmptyBands();
   }

   public static void main (String[] args) {
      RandomGenerator.setSeed (0x1234);
      PowerFrameMaterialTest tester = new PowerFrameMaterialTest();
      tester.runtest();
   }
}
