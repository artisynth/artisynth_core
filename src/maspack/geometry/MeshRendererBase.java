/**
 * Copyright (c) 2014, by the Authors: John E Lloyd (UBC), Antonio Sanchez (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.ArrayList;
import java.util.Arrays;

import maspack.matrix.Point3d;
import maspack.matrix.Vector3d;
import maspack.render.RenderObject;
import maspack.render.RenderProps;
import maspack.render.Renderer;
import maspack.render.Renderer.ColorInterpolation;
import maspack.render.Renderer.LineStyle;
import maspack.render.Renderer.Shading;

public abstract class MeshRendererBase {
   
   private MeshBase myMesh;
   private RenderObject myRob;
   private RobSignature mySignature;

   // render object for drawing normals, or null if normals are not drawn
   private RenderObject myNormalRob;
   // mesh version for which myNormalRob was built
   private int myNormalRobVersion = -1;
   // normal length used to build myNormalRob
   private double myNormalRobLen;
   // indices of the normals drawn by myNormalRob
   private int[] myNormalIdxs;
   // vertex indices of the normals drawn by myNormalRob
   private int[] myNormalVtxIdxs;

   protected class RobSignature {
      MeshBase mesh;
      int version;

      public RobSignature (MeshBase mesh, RenderProps props) {
         this.mesh = mesh;
         this.version = mesh.getVersion();
      }
      
      public MeshBase getMesh() {
         return mesh;
      }

      public boolean equals (RobSignature other) {
         return (other != null &&
         other.mesh == mesh &&
         other.version == version);
      }
   }

   
   public MeshRendererBase(MeshBase mesh) {
      myMesh = mesh;
      mySignature = null;
   }


   protected boolean usingHSV (MeshBase mesh) {
      return (mesh.hasColors() && 
      mesh.getColorInterpolation() == ColorInterpolation.HSV);
   }

   protected RobSignature createSignature (MeshBase mesh, RenderProps props) {
      return new RobSignature (mesh, props);
   }

   private boolean renderObjectNeedsBuilding (
      MeshBase mesh, RenderProps props, RobSignature a, RobSignature b) {
      if (!a.equals (b)) {
         return true;
      }
      else {
         return false;
      }
   }      

   protected void addPositions (RenderObject r, MeshBase mesh) {
      boolean useRenderData = mesh.isRenderBuffered() && !mesh.isFixed();
      for (int i=0; i<mesh.numVertices(); i++) {
         Vertex3d vtx = mesh.getVertex(i);
         Point3d pos = useRenderData ? vtx.myRenderPnt : vtx.pnt;
         r.addPosition((float)pos.x, (float)pos.y, (float)pos.z);
      }
   }

   protected void addNormals (RenderObject r, MeshBase mesh) {
      if (mesh.hasNormals()) {
         ArrayList<Vector3d> nrms = mesh.getNormals();
         for (int i=0; i<nrms.size(); i++) {
            Vector3d nrm = nrms.get(i);
            r.addNormal((float)nrm.x, (float)nrm.y, (float)nrm.z);
         }
      }
   }

   protected void addColors (RenderObject r, MeshBase mesh) {
      if (mesh.hasColors()) {
         ArrayList<float[]> colors = mesh.getColors();
         for (int i=0; i<colors.size(); i++) {
            r.addColor(colors.get(i));
         }
      }
   }

   protected void updatePositions (RenderObject r, MeshBase mesh) {
      boolean useRenderData = mesh.isRenderBuffered() && !mesh.isFixed();
      int numv = mesh.numVertices();
      for (int i=0; i<numv; i++) {
         Vertex3d vtx = mesh.getVertex(i);
         Point3d pos = useRenderData ? vtx.myRenderPnt : vtx.pnt;
         r.setPosition(i, (float)pos.x, (float)pos.y, (float)pos.z);
      }
   }

   protected void updateNormals (RenderObject r, MeshBase mesh) {
      if (mesh.hasNormals()) {
         ArrayList<Vector3d> nrms = mesh.getNormals();
         for (int i=0; i<nrms.size(); i++) {
            Vector3d nrm = nrms.get(i);
            r.setNormal(i, (float)nrm.x, (float)nrm.y, (float)nrm.z);
         }
      }
   }

   protected void updateColors (RenderObject r, MeshBase mesh) {
      if (mesh.hasColors()) {
         ArrayList<float[]> colors = mesh.getColors();
         for (int i=0; i<colors.size(); i++) {
            float[] color = colors.get(i);
            r.setColor (i, color[0], color[1], color[2], color[3]);
         }
      }
   }

   protected void addTextureCoords (RenderObject r, MeshBase mesh) {
      if (mesh.hasTextureCoords()) {
         ArrayList<Vector3d> coords = mesh.getTextureCoords();
         for (int i=0; i<coords.size(); i++) {
            Vector3d coord = coords.get(i);
            r.addTextureCoord((float)coord.x, (float)coord.y);
         }
      }
   }
   
   protected void updateTextureCoords (RenderObject r, MeshBase mesh) {
      if (mesh.hasTextureCoords()) {
         ArrayList<Vector3d> coords = mesh.getTextureCoords ();
         for (int i=0; i<coords.size(); i++) {
            Vector3d color = coords.get(i);
            r.setTextureCoord (i, (float)color.x, (float)color.y);
         }
      }
   }

   protected RenderObject buildRenderObject (MeshBase mesh, RenderProps props) {

      RenderObject r = new RenderObject();
      addPositions (r, mesh);
      addNormals (r, mesh);
      addColors (r, mesh);
      addTextureCoords (r, mesh);

      return r;
   }

   protected void updateRenderObject (MeshBase mesh, RenderProps props, RenderObject robj) {
      if (!mesh.isFixed()) {
         updatePositions (robj, mesh);
         updateNormals (robj, mesh);
      }
      if (!mesh.isColorsFixed()) {
         updateColors (robj, mesh);
      }
      if (!mesh.isTextureCoordsFixed ()) {
         updateTextureCoords (robj, mesh);
      }
   }
   
   /**
    * Computes the length used for rendering normals, based on the value
    * returned by {@link MeshBase#getNormalRenderLen}.
    */
   protected double computeNormalRenderLen (MeshBase mesh) {
      double len = mesh.getNormalRenderLen();
      if (len < 0) {
         Vector3d pmin = new Vector3d();
         Vector3d pmax = new Vector3d();
         mesh.getLocalBounds (pmin, pmax);
         len = -len*0.5*pmin.distance (pmax);
      }
      return len;
   }

   /**
    * Finds the normals to be rendered and their associated vertices, using
    * the normal and vertex indices. A normal shared by several feature
    * vertices is associated with the first vertex found.
    */
   private void findNormalVertices (MeshBase mesh, int numn) {
      int[] vtxIdxs = new int[numn];
      Arrays.fill (vtxIdxs, -1);
      int[] nidxs = mesh.getNormalIndices();
      int num = 0;
      if (nidxs != null) {
         int[] vidxs = mesh.createVertexIndices();
         int n = Math.min (nidxs.length, vidxs.length);
         for (int k=0; k<n; k++) {
            int ni = nidxs[k];
            if (ni >= 0 && ni < numn && vtxIdxs[ni] == -1) {
               vtxIdxs[ni] = vidxs[k];
               num++;
            }
         }
      }
      myNormalIdxs = new int[num];
      myNormalVtxIdxs = new int[num];
      int j = 0;
      for (int i=0; i<numn; i++) {
         if (vtxIdxs[i] != -1) {
            myNormalIdxs[j] = i;
            myNormalVtxIdxs[j] = vtxIdxs[i];
            j++;
         }
      }
   }

   /**
    * Sets or adds the positions of the normal render object.
    */
   private void setNormalPositions (
      RenderObject r, MeshBase mesh, ArrayList<Vector3d> nrms,
      double len, boolean add) {
      boolean useRenderData = mesh.isRenderBuffered() && !mesh.isFixed();
      Point3d tip = new Point3d();
      for (int j=0; j<myNormalIdxs.length; j++) {
         Vertex3d vtx = mesh.getVertex (myNormalVtxIdxs[j]);
         Point3d pos = useRenderData ? vtx.myRenderPnt : vtx.pnt;
         Vector3d nrm = nrms.get (myNormalIdxs[j]);
         double mag = nrm.norm();
         tip.scaledAdd (mag > 0 ? len/mag : 0, nrm, pos);
         if (add) {
            r.addPosition ((float)pos.x, (float)pos.y, (float)pos.z);
            r.addPosition ((float)tip.x, (float)tip.y, (float)tip.z);
         }
         else {
            r.setPosition (2*j, (float)pos.x, (float)pos.y, (float)pos.z);
            r.setPosition (2*j+1, (float)tip.x, (float)tip.y, (float)tip.z);
         }
      }
   }

   /**
    * Builds or updates the render object used for rendering normals.
    */
   protected void prerenderNormals (MeshBase mesh) {
      double len = computeNormalRenderLen (mesh);
      ArrayList<Vector3d> nrms = (len > 0 ? mesh.getNormals() : null);
      if (nrms == null || mesh.numVertices() == 0) {
         myNormalRob = null;
         return;
      }
      RenderObject r = myNormalRob;
      if (r == null || myNormalRobVersion != mesh.getVersion() ||
          myNormalIdxs == null ||
          (myNormalIdxs.length > 0 &&
           myNormalIdxs[myNormalIdxs.length-1] >= nrms.size())) {
         findNormalVertices (mesh, nrms.size());
         r = new RenderObject();
         setNormalPositions (r, mesh, nrms, len, /*add=*/true);
         for (int j=0; j<myNormalIdxs.length; j++) {
            r.addLine (r.addVertex (2*j), r.addVertex (2*j+1));
         }
         myNormalRobVersion = mesh.getVersion();
      }
      else if (!mesh.isFixed() || len != myNormalRobLen) {
         setNormalPositions (r, mesh, nrms, len, /*add=*/false);
      }
      myNormalRobLen = len;
      myNormalRob = r;
   }

   /**
    * Renders the mesh normals, if enabled. Should be called by subclass
    * {@code render()} methods after the mesh-to-world transform has been
    * applied to the model matrix. Normals are drawn using the {@code
    * lineColor} and {@code lineStyle} properties. For solid line styles, the
    * line radius is determined from the normal length.
    *
    * @param renderer renderer to draw the normals
    * @param props render properties
    * @param highlight if {@code true}, render using highlighting
    */
   protected void renderNormals (
      Renderer renderer, RenderProps props, boolean highlight) {
      RenderObject r = myNormalRob;
      if (r == null || r.numLines() == 0) {
         return;
      }
      Shading savedShading = renderer.getShading();
      renderer.setLineColoring (props, highlight);
      LineStyle style = props.getLineStyle();
      if (style == LineStyle.LINE) {
         int width = props.getLineWidth();
         if (width > 0) {
            renderer.setShading (Shading.NONE);
            renderer.drawLines (r, LineStyle.LINE, width);
         }
      }
      else {
         renderer.setShading (props.getShading());
         renderer.drawLines (
            r, style, myNormalRobLen*renderer.getAxisRadiusRatio());
      }
      renderer.setShading (savedShading);
   }

   public MeshBase getMesh() {
      return myMesh;
   }
   
   public RenderObject getRenderObject() {
      return myRob;
   }

   /**
    * Updates rendering information
    * @param props render properties
    */
   public void prerender (RenderProps props) {

      RobSignature sig = createSignature (myMesh, props);
      if (myRob == null ||
          renderObjectNeedsBuilding (myMesh, props, sig, mySignature)) {
         RenderObject robj = buildRenderObject (myMesh, props);
         myRob = robj;
         mySignature = sig;
      }
      else {
         updateRenderObject (myMesh, props, myRob);
      }
      prerenderNormals (myMesh);
   }


   public abstract void render (Renderer renderer, RenderProps props, int flags);

}

