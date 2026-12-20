package artisynth.demos.tutorial;

import java.awt.Color;

import artisynth.core.mechmodels.CylinderRegion;
import artisynth.core.mechmodels.FrameMarker;
import artisynth.core.mechmodels.HingeJoint;
import artisynth.core.mechmodels.MechModel;
import artisynth.core.mechmodels.PointRegionForce;
import artisynth.core.mechmodels.RigidBody;
import artisynth.core.workspace.RootModel;
import maspack.geometry.MeshFactory;
import maspack.geometry.PolygonalMesh;
import maspack.matrix.Point3d;
import maspack.matrix.RigidTransform3d;
import maspack.render.RenderProps;

/**
 * A two-link pendulum in which the second "joint" is implemented by a
 * half-cylinder region, attached to the distal end of the first link, which
 * confines two markers attached to the proximal end of the second link.
 */
public class CylinderRegionWithLinkage extends RootModel {

   double len0 = 0.35;  // link0 length, between joint locations
   double wid0 = 0.15;  // link0 width, along the hinge axis
   double thk0 = 0.1;   // link0 thickness

   double len1 = 0.25;  // link1 length, between rounding centers
   double wid1 = 0.1;   // link1 width, along the hinge axis
   double thk1 = 0.08;  // link1 thickness

   double rad = thk0/2; // region radius

   public void build (String[] args) {
      MechModel mech = new MechModel ("mech");
      mech.setInertialDamping (1.0);
      addModel (mech);

      // create the links, both horizontal along x. link0 is created from a
      // mesh with a flat end at -z and a rounded end at +z, whose rounding
      // center is a distance len0 from the flat end. Its rounded end is
      // proximal, centered on the hinge at the origin.
      PolygonalMesh mesh0 = MeshFactory.createRoundedBox (
         len0, thk0, wid0, 1, 1, 1, /*nslices=*/20, /*flatBottom=*/true);
      mesh0.transform (new RigidTransform3d (0, 0, 0, 0, 1, 0, -Math.PI/2));
      RigidBody link0 = RigidBody.createFromMesh (
         "link0", mesh0, /*density=*/1000.0, /*scale=*/1.0);
      link0.setPose (new RigidTransform3d (len0/2, 0, 0));
      mech.addRigidBody (link0);
      // link1 is rounded at both ends, and positioned so that its proximal
      // tip lies inside the region, halfway between the axis and the curved
      // surface
      PolygonalMesh mesh1 = MeshFactory.createRoundedBox (
         len1, thk1, wid1, 1, 1, 1, /*nslices=*/20, /*flatBottom=*/false);
      mesh1.transform (new RigidTransform3d (0, 0, 0, 0, 1, 0, Math.PI/2));
      RigidBody link1 = RigidBody.createFromMesh (
         "link1", mesh1, /*density=*/1000.0, /*scale=*/1.0);
      link1.setPose (new RigidTransform3d (len0+rad/2+thk1/2+len1/2, 0, 0));
      mech.addRigidBody (link1);

      // hinge joint connecting link0 to ground, with its axis along y
      HingeJoint joint = new HingeJoint (
         link0, new RigidTransform3d (0, 0, 0, 1, 0, 0, -Math.PI/2));
      joint.setShaftLength (1.2*wid0);
      joint.setShaftRadius (0.01);
      mech.addBodyConnector (joint);

      // half-cylinder region at the distal end of link0, with its z axis
      // parallel to y and its flat face against the end of link0
      CylinderRegion region = new CylinderRegion ("region", rad, wid0);
      region.setThetaRange (-90, 90);
      region.setPose (new RigidTransform3d (len0, 0, 0, 1, 0, 0, -Math.PI/2));
      mech.addFrame (region);
      mech.attachFrame (region, link0);

      // force confining two markers, located at the proximal tip of link1
      // and spaced along the hinge axis, to the region
      PointRegionForce rforce = new PointRegionForce ("regionForce", region);
      for (double y : new double[] { -0.3*wid1, 0.3*wid1 }) {
         FrameMarker mkr = link1.addMarker (new Point3d (-len1/2-thk1/2, y, 0));
         rforce.addPoint (mkr);
      }
      rforce.setStiffness (1e5);
      rforce.setDamping (700);
      mech.addForceEffector (rforce);

      // render properties
      RenderProps.setFaceColor (mech, new Color (0.8f, 0.8f, 1f));
      RenderProps.setFaceColor (joint, Color.BLUE);
      RenderProps.setFaceColor (region, new Color (0.7f, 1f, 0.7f));
      RenderProps.setAlpha (region, 0.5);
      RenderProps.setSphericalPoints (mech, 0.012, new Color (0f, 0.3f, 0f));
   }
}
