/**
 * Copyright (c) 2014, by the Authors: John E Lloyd (UBC), Antonio Sanchez (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;


import maspack.render.RenderObject;
import maspack.render.RenderProps;
import maspack.render.Renderer;
import maspack.render.Renderer.ColorInterpolation;
import maspack.render.Renderer.PointStyle;
import maspack.render.Renderer.Shading;

/**
 * Utility class for rendering {@link PointMesh} objects.
 */
public class PointMeshRenderer extends MeshRendererBase {

   // with and without normals
   // with and without colors
   // with and without shading
   // change pointStyle, pointColor, pointRadius

   public PointMeshRenderer(PointMesh mesh) {
      super(mesh);
   }

   @Override
   protected RenderObject buildRenderObject (MeshBase mesh, RenderProps props) {
      RenderObject r = super.buildRenderObject (mesh, props);
      PointMesh pmesh = (PointMesh)mesh;

      int[] nidxs = pmesh.hasNormals() ? pmesh.getNormalIndices() : null;
      int[] cidxs = pmesh.hasColors() ? pmesh.getColorIndices() : null;
      int[] tidxs = pmesh.hasTextureCoords () ? pmesh.getTextureIndices () : null;
      
      int numv = pmesh.numVertices();
      for (int i=0; i<numv; i++) {
         r.addVertex (
            i,
            nidxs != null ? nidxs[i] : -1,
            cidxs != null ? cidxs[i] : -1,
            tidxs != null ? tidxs[i] : -1);
         r.addPoint (i);            
      }
      return r;
   }

   @Override
   public PointMesh getMesh() {
      return (PointMesh)super.getMesh ();
   }
   
   @Override
   public void render (Renderer renderer, RenderProps props, int flags) {

      PointMesh mesh = getMesh ();
      RenderObject rob = getRenderObject ();
      
      if (mesh.numVertices() == 0) {
         return;
      }
      boolean highlight = ((flags & Renderer.HIGHLIGHT) != 0);

      renderer.pushModelMatrix();
      if (mesh.isRenderBuffered()) {
         renderer.mulModelMatrix (mesh.getXMeshToWorldRender());
      }
      else {
         renderer.mulModelMatrix (mesh.XMeshToWorld);
      }

      float savedLineWidth = renderer.getLineWidth();
      Shading savedShadeModel = renderer.getShading();

      //      if (renderer.isSelecting()) {
      //         shading = Shading.NONE;
      //      }

      PointStyle pointStyle = props.getPointStyle();
      if (pointStyle == PointStyle.POINT && !mesh.hasNormals()) {
         renderer.setShading (Shading.NONE);
      }
      else {
         renderer.setShading (props.getShading());
      }
      ColorInterpolation savedColorInterp = null;
      if (usingHSV(mesh)) {
         savedColorInterp =
             renderer.setColorInterpolation (ColorInterpolation.HSV);
      }
      renderer.setPointColoring (props, highlight);
      switch (pointStyle) {
         case POINT: {
            int size = props.getPointSize();
            if (size > 0) {
               renderer.drawPoints (rob, PointStyle.POINT, size);
            }
            break;
         }
         case CUBE:
         case SPHERE: {
            double rad = props.getPointRadius();
            if (rad > 0) {
               renderer.drawPoints (rob, pointStyle, rad);
            }
            break;
         }
      }
      if (savedColorInterp != null) {
         renderer.setColorInterpolation (savedColorInterp);
      }
      renderNormals (renderer, props, highlight);
      
      renderer.setLineWidth (savedLineWidth);
      renderer.setShading (savedShadeModel);

      renderer.popModelMatrix();
   }
}
