package artisynth.demos.test;

import java.awt.Color;
import java.io.IOException;
import javax.swing.JSeparator;

import artisynth.core.gui.ControlPanel;
import artisynth.demos.tutorial.ElasticFoundationContact;
import artisynth.core.materials.LinearElasticContact;
import artisynth.core.materials.AreaCompliantContact;
import artisynth.core.mechmodels.CollisionBehavior;
import artisynth.core.femmodels.*;
import artisynth.core.femmodels.FemModel.*;
import artisynth.core.materials.*;
import artisynth.core.mechmodels.CollisionBehavior.ColorMapType;
import artisynth.core.mechmodels.CollisionBehavior.Method;
import artisynth.core.mechmodels.CollisionBehavior.VertexPenetrations;
import artisynth.core.mechmodels.CollisionManager;
import artisynth.core.mechmodels.MechModel;
import artisynth.core.mechmodels.FrameMarker;
import artisynth.core.mechmodels.RigidBody;
import artisynth.core.modelbase.*;
import artisynth.core.mechmodels.MechSystemSolver.PosStabilization;
import artisynth.core.workspace.RootModel;
import maspack.geometry.MeshFactory;
import maspack.geometry.Face.FaceFilter;
import maspack.geometry.*;
import maspack.geometry.PolygonalMesh;
import maspack.matrix.*;
import maspack.spatialmotion.*;
import maspack.render.RenderProps;
import maspack.render.Renderer.FaceStyle;
import maspack.util.PathFinder;

public class ThinFemContact extends RootModel {

   double s = 1/25.0; 

   double innerBowlRadius = s*0.89;
   double outerBowlRadius = s*1.00;
   double ballRadius = s*0.66;
   int ballDivisions = 3;
   int bowlDivisions = 4;

   double bowlFemOffset = 0;
   double[] bowlFemDepths = new double[] { s*0.04, s*0.04 };
   double ballFemOffset = 0;
   double[] ballFemDepths = new double[] { s*0.04, s*0.04 };
   RigidBody myBall;

   class ForceController extends ControllerBase {

      public void apply (double t0, double t1) {
         double fmag = 200;
         double tscale = 0.1;
         if (t1 < tscale) {
            // scale up force
            fmag *= t1/tscale;
         }
         double period = 0.6;
         double maxAng = 0; //Math.toRadians(30);
         if (t1 >= tscale && t1 < tscale + period) {
            double ang = maxAng*Math.sin (2*Math.PI*((t1-tscale)/period));
            double sin = Math.sin(ang);
            double cos = Math.cos(ang);
            myBall.setExternalForce (
               new Wrench (-fmag*sin, 0, -fmag*cos, 0, 0, 0));
         }
         else {
            myBall.setExternalForce (
               new Wrench (0, 0, -fmag, 0, 0, 0));
         }
         
      }
   }

   /**
    * Chooses faces whose z coordinates are all outside a prescribed plane
    */
   class PlaneFaceFilter implements FaceFilter {

      Plane myPlane;

      PlaneFaceFilter (Plane plane) {
         myPlane = plane;
      }

      public boolean faceIsValid(Face f) {
         for (Vertex3d vtx : f.getVertices()) {
            if (myPlane.distance (vtx.pnt) <= 0) {
               return false;
            }
         }
         return true;
      }
   }

   public void build (String[] args) throws IOException {
      MechModel mech = new MechModel ("mech");
      mech.setGravity (0, 0, -9.8);
      mech.setStabilization (PosStabilization.GlobalMass);
      addModel (mech);
      
      // default fem material and damping properties
      double massDamping = 1.0;
      double stiffnessDamping = 0.0;
      double E = 5e6;
      double nu = 0.45;
      FemMaterial mat = new LinearMaterial(E, nu);
      //FemMaterial mat = new MooneyRivlinMaterial (E/6, 0, 0, 0, 0, E*100);

      // create the mesh for the bowl
      PolygonalMesh mesh = MeshFactory.createIcosahedralBowl (
         innerBowlRadius, outerBowlRadius, bowlDivisions);
      // create the bowl from the mesh and make it non-dynamic
      // RigidBody bowl =
      //    RigidBody.createFromMesh (
      //       "bowl", mesh, /*density=*/1000.0, /*scale=*/1.0);
      // mech.addRigidBody (bowl);
      // bowl.setDynamic (false);

      // create another spherical mesh to define the ball            
      mesh = MeshFactory.createIcosahedralSphere (ballRadius, ballDivisions);
      // create the ball from the mesh
      myBall =
         RigidBody.createFromMesh (
            "ball", mesh, /*density=*/1000.0, /*scale=*/1.0);
      // move the ball into an appropriate "drop" position
      //myBall.setPose (new RigidTransform3d (s*0.05, 0, -s*0.07));
      myBall.setPose (new RigidTransform3d (0, 0, -s*0.07));
      myBall.setInertialDamping (1.0);
      mech.addRigidBody (myBall);     

      // add a marker to the ball to provide a point to apply force to
      // FrameMarker mkr = mech.addFrameMarker (
      //    myBall, new Point3d (ballRadius*0.2, 0, -ballRadius*0.2));
      // mkr.setExternalForce (new Vector3d (0, 0, -150));

      // Create FEM layer for the ball
      FemModel3d ballFem = FemFactory.createExtrusion (
         null, ballFemDepths, ballFemOffset, myBall.getSurfaceMesh(), 
         new PlaneFaceFilter (new Plane (0, 0, -1, 0)));
      ballFem.setMaterial (mat);
      ballFem.setMassDamping (massDamping);
      ballFem.setStiffnessDamping (stiffnessDamping);
      // Transform FEM to match ball pose
      ballFem.transformGeometry (myBall.getPose());
      mech.addModel (ballFem);

      // Attach ballFem base nodes to the ball. By the way the extrusion
      // mesh is constucted, these will be the first 1/3 of the nodes.
      for (int i=0; i<ballFem.numNodes()/3; i++) {
         mech.attachPoint (ballFem.getNode(i), myBall);
      }

      // Create FEM layer for the bowl, and attach the base nodes
      // to the bowl
      // Create the bowl Fem by extruding a hemispherical mesh that 
      // matches its inner surface
      mesh = MeshFactory.createIcosahedralHemisphere (
         innerBowlRadius, bowlDivisions);
      mesh.flip(); // flip mesh orientation
      FemModel3d bowlFem = FemFactory.createExtrusion (
         null, bowlFemDepths, bowlFemOffset, mesh, /*faceFilter*/null);
      bowlFem.setMaterial (mat);
      bowlFem.setMassDamping (massDamping);
      bowlFem.setStiffnessDamping (stiffnessDamping);
      mech.addModel (bowlFem);
      for (int i=0; i<bowlFem.numNodes()/3; i++) {
         bowlFem.getNode(i).setDynamic (false);
      }

      // set collisions between the ballFem and bowlFem
      mech.setCollisionBehavior (ballFem, bowlFem, true);
      mech.setUseImplicitFriction (true);

      // contact rendering: render contact pressures
      CollisionManager cm = mech.getCollisionManager();
      cm.setDrawColorMap (ColorMapType.CONTACT_PRESSURE);
      cm.setVertexPenetrations (VertexPenetrations.FIRST_COLLIDABLE);
      cm.setContactForceLenScale (s*0.001);

      double L = s*0.08; // layer thickness
      ContactForceBehavior fcomp =
         new AreaCompliantContact (/*Ka=*/10*E/L);
      cm.setForceBehavior (fcomp);

      RenderProps.setSolidArrowLines (cm, s*0.002, new Color (0.2f, 0.4f, 1f));
      RenderProps.setEdgeWidth (cm, 2);
      RenderProps.setEdgeColor (cm, Color.GREEN);
      RenderProps.setVisible (cm, true);
      RenderProps.setVisible (bowlFem, false);
      RenderProps.setDrawEdges (mech, true); // draw edges for all meshes
      RenderProps.setSphericalPoints (mech, s*0.005, Color.BLUE);
      RenderProps.setFaceColor (myBall, new Color (0.8f, 0.8f, 1f));
      RenderProps.setFaceColor (bowlFem, new Color (0.8f, 1f, 0.8f));
      RenderProps.setFaceColor (ballFem, new Color (0.8f, 1f, 0.8f));
      ballFem.setSurfaceRendering (SurfaceRender.Shaded);
      bowlFem.setSurfaceRendering (SurfaceRender.Shaded);

      // create a panel to allow control over some of the force behavior
      // parameters and rendering properties
      ControlPanel panel = new ControlPanel("options");
      panel.addWidget (cm, "colorMapRange");
      panel.addWidget ("material", ballFem, bowlFem);
      panel.addWidget ("particleDamping", ballFem, bowlFem);
      panel.addWidget ("stiffnessDamping", ballFem, bowlFem);
      panel.addWidget ("forceBehavior", cm);
      panel.addWidget ("bilateralVertexContact", cm);
      panel.addWidget ("smoothVertexContacts", cm);
      panel.addWidget ("colliderType", cm);
      panel.addWidget ("vertexPenetrations", cm);
      panel.addWidget ("vertexContactType", cm);

      panel.addWidget (new JSeparator());
      panel.addWidget ("useImplicitFriction", mech);
      panel.addWidget ("warmStartLCPs", mech);
      panel.addWidget ("stabilization", mech);
      panel.addWidget ("penetrationTol", mech);
      panel.addWidget (new JSeparator());
      panel.addWidget ("drawContactNormals", cm);
      panel.addWidget ("ballFemVisible", "visible", ballFem.getRenderProps());
      panel.addWidget ("bowlFemVisible", "visible", bowlFem.getRenderProps());

      addController (new ForceController());

      addControlPanel (panel);
   }

// may need to add this the build() method:
//    if (mech.getUseImplicitFriction()) {
//       mech.setCompliantContact();
//    }
}


