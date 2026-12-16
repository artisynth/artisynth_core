package artisynth.core.mechmodels;

import java.util.*;

import maspack.util.*;
import maspack.matrix.*;
import maspack.geometry.*;
import maspack.geometry.MeshFactory.FaceType;

import artisynth.core.mechmodels.CollisionBehavior.Method;
import artisynth.core.mechmodels.CollisionBehavior.VertexPenetrations;

/**
 * Tests aspects of contact handling performed by CollisionHandler.
 */
public class CollisionHandlerTest extends UnitTest {

   static final double SPHERE_RAD = 0.02;  // radius of the fixed sphere
   static final double PLATE_THICK = 0.002; // plate thickness
   static final double STEP = 0.01;        // step size
   static final double GRAVITY = 9.8;

   /**
    * Creates a coarse icosahedral sphere, rotated so that the center of a
    * face lies on top (along the z axis), where the flat face is furthest
    * from the true sphere.
    */
   PolygonalMesh createFaceUpSphere (double rad, int divisions) {
      PolygonalMesh mesh = MeshFactory.createIcosahedralSphere (rad, divisions);
      Point3d top = new Point3d();
      Point3d cent = new Point3d();
      for (Face face : mesh.getFaces()) {
         face.computeCentroid (cent);
         if (cent.z > top.z) {
            top.set (cent);
         }
      }
      RotationMatrix3d R = new RotationMatrix3d();
      R.rotateZDirection (top);
      mesh.inverseTransform (new RigidTransform3d (Vector3d.ZERO, R));
      return mesh;
   }

   /**
    * Results of a resting contact simulation.
    */
   class RestingResult {
      int numToggles;    // number of times the active contact count changed
      double maxSpeed;   // maximum plate speed
      int maxContacts;   // maximum number of active contacts
   }

   /**
    * Simulates a rigid plate, constrained to translate vertically, resting
    * under gravity on a fixed, coarse, faceted sphere, using unilateral
    * vertex penetration contact with the plate vertices penetrating the
    * sphere, and returns statistics collected over the second half of the
    * simulation, when the plate should be at rest.
    */
   RestingResult simulateRestingPlate (boolean smooth, int sphereDivs) {
      MechModel mech = new MechModel ("mech");
      mech.setMaxStepSize (STEP);
      mech.setGravity (0, 0, -GRAVITY);

      RigidBody sphere = RigidBody.createFromMesh (
         "sphere", createFaceUpSphere (SPHERE_RAD, sphereDivs), 1000, 1);
      sphere.setDynamic (false);
      mech.addRigidBody (sphere);

      // plate initially penetrates the sphere slightly
      double zplate = SPHERE_RAD + PLATE_THICK/2 - 1e-4;
      PolygonalMesh plateMesh = MeshFactory.createBox (
         0.02, 0.02, PLATE_THICK, new Point3d (0, 0, zplate),
         30, 30, 1, /*addNormals=*/false, FaceType.TRI);
      RigidBody plate = RigidBody.createFromMesh ("plate", plateMesh, 1e6, 1);
      mech.addRigidBody (plate);
      mech.addBodyConnector (
         new SliderJoint (plate, new RigidTransform3d (0, 0, zplate)));

      CollisionBehavior behav = new CollisionBehavior (true, 0);
      behav.setMethod (Method.VERTEX_PENETRATION);
      behav.setVertexPenetrations (VertexPenetrations.FIRST_COLLIDABLE);
      behav.setBilateralVertexContact (false);
      behav.setSmoothVertexContacts (smooth);
      mech.setCollisionBehavior (plate, sphere, behav);
      CollisionResponse resp = mech.setCollisionResponse (plate, sphere);

      RestingResult res = new RestingResult();
      mech.initialize (0);
      double tend = 0.6;
      int nsteps = (int)Math.round (tend/STEP);
      int lastNum = -1;
      for (int k=0; k<nsteps; k++) {
         double t0 = k*STEP;
         double t1 = t0 + STEP;
         mech.preadvance (t0, t1, /*flags=*/0);
         mech.advance (t0, t1, /*flags=*/0);
         if (t1 > tend/2) {
            int num = 0;
            for (ContactData cd : resp.getContactData()) {
               if (cd.getContactForceScalar() != 0) {
                  num++;
               }
            }
            if (lastNum != -1 && num != lastNum) {
               res.numToggles++;
            }
            lastNum = num;
            res.maxContacts = Math.max (res.maxContacts, num);
            res.maxSpeed = Math.max (
               res.maxSpeed, plate.getVelocity().v.norm());
         }
      }
      return res;
   }

   /**
    * Checks that a plate resting on a faceted sphere stays at rest, with
    * smoothing (Nagata interpolation) of the contact normals either enabled
    * or disabled. With smoothing, the contact gap must still be measured to
    * the flat face, since penetration is detected against the flat face:
    * measuring it to the curved patch, which bulges outside the faces of a
    * convex mesh, makes the correction push vertices out of the flat mesh,
    * so that contact is lost and regained every step and the plate
    * oscillates between falling and stopping.
    */
   public void testRestingContact (boolean smooth) {
      for (int divs=2; divs<=3; divs++) {
         RestingResult res = simulateRestingPlate (smooth, divs);
         String msg = "smooth=" + smooth + ", sphere divisions=" + divs;
         check (msg + ": no active contacts", res.maxContacts > 0);
         check (msg + ": active contacts changed " + res.numToggles +
                " times at rest", res.numToggles == 0);
         // speed after falling for 1% of a step
         double maxSpeed = 0.01*GRAVITY*STEP;
         check (msg + ": plate speed " + res.maxSpeed + " at rest",
                res.maxSpeed < maxSpeed);
      }
   }

   public void test() {
      testRestingContact (/*smooth=*/false);
      testRestingContact (/*smooth=*/true);
   }

   public static void main (String[] args) {
      CollisionHandlerTest tester = new CollisionHandlerTest();
      tester.runtest();
   }
}
