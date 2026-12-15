package maspack.collision;

/**
 * Specifies how the opposing surface point is determined for each
 * penetrating vertex in vertex-based contact.
 */
public enum VertexContactType {
   /**
    * The opposing point is the nearest point on the opposing mesh, and the
    * contact normal is the normal of the nearest face.
    */
   NEAREST_FACE,

   /**
    * The opposing point is found by casting a ray from the vertex along the
    * negative of its (angle-weighted) vertex normal, accepting only faces
    * whose normals oppose the vertex normal. The contact normal is the
    * negative vertex normal. If no such face is found, the method reverts to
    * {@link #NEAREST_FACE}.
    */
   VERTEX_NORMAL_RAY
}
