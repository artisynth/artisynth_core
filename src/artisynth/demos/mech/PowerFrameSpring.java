package artisynth.demos.mech;

import java.awt.Color;
import java.io.*;
import java.util.*;

import artisynth.core.workspace.*;
import artisynth.core.mechmodels.*;
import artisynth.core.modelbase.*;
import artisynth.core.femmodels.*;
import artisynth.core.materials.*;
import artisynth.core.probes.*;

import maspack.util.*;
import maspack.matrix.*;
import maspack.geometry.*;
import maspack.render.*;
import maspack.render.Renderer.*;
import maspack.properties.*;

public class PowerFrameSpring extends RootModel {

   private static final double DTOR = Math.PI/180.0;
   
   public static boolean omitFromMenu = true;

   public void build (String[] args) {
      MechModel mech = new MechModel ("mech");
      addModel (mech);

      PolygonalMesh mesh = MeshFactory.createTorus (0.5, 0.1, 25, 25);
      mesh.transform (new RigidTransform3d (0, 0, 0, 0, 0, Math.PI/2));
      RigidBody torus = RigidBody.createFromMesh (
         "torus", mesh, 1000.0, /*scale*/1.0);
      torus.setDynamic (false);
      mech.addRigidBody (torus);

      mesh = MeshFactory.createRoundedCylinder (
         /*r*/0.1, /*h*/0.5, /*nslices*/25, /*nsegs*/4, /*flatBottom*/false);
      RigidBody cylinder = RigidBody.createFromMesh (
         "cylinder", mesh, 1000.0, /*scale*/1.0);
      mech.addRigidBody (cylinder);
      mech.setInertialDamping (2.0);

      PowerFrameMaterial fmat = new PowerFrameMaterial();
      // set stiffnesses to limit sliding and rotation
      fmat.setStiffness (10000, 10000, 10000);
      fmat.setRotaryStiffness (10000, 10000, 0);
      // use a rotary deadband to provide some unimpeded rotations
      fmat.setLowerRotaryDeadband (-DTOR*60, -DTOR*60, 0);
      fmat.setUpperRotaryDeadband (DTOR*60, DTOR*60, 0);
      FrameSpring fspring = new FrameSpring ("fspring", fmat);
      fspring.setFrames (torus, cylinder, new RigidTransform3d());
      mech.addFrameSpring (fspring);

      RenderProps.setFaceColor (mech, new Color (1f, 1f, 0.8f));

   }


}
