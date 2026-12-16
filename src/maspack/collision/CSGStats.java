/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

/**
 * Status and diagnostics for one primitive operation of a {@link
 * CSGBuilder}. The fields are set by the builder and should be treated as
 * read-only.
 */
public class CSGStats {

   /**
    * Overall status of an operation.
    */
   public enum Status {
      /**
       * No problems were found.
       */
      OK,

      /**
       * The result was produced, but the input was ill-posed (open meshes
       * whose levels could not be determined consistently).
       */
      WARNING,

      /**
       * An invariant of the engine was violated, the result is not
       * manifold, or (for closed inputs) not closed, or the engine threw an
       * exception.
       */
      FAILED;

      /**
       * Returns the more severe of this status and {@code s}.
       */
      Status worst (Status s) {
         return s.ordinal() > ordinal() ? s : this;
      }
   };

   /** Overall status. */
   public Status status = Status.OK;

   /** Every edge of the result has exactly two faces (and the result is
    * manifold); {@code true} for an empty result. */
   public boolean isClosed;

   /** The result has no non-manifold edges or vertices; {@code true} for an
    * empty result. */
   public boolean isManifold;

   /** Number of violated engine invariants; expected to be 0. */
   public int numInvariantErrors;

   /** Open input: components with conflicting levels (ill-posed). */
   public int numOpenLevelConflicts;

   /** Open input: components whose levels span more than two values
    * (ill-posed). */
   public int numOpenLevelRanges;

   /** Triangles still ill-conditioned after reconditioning. */
   public int numReconRemainingBad;

   /** Open input: floating contour loops of zero area that were ignored. */
   public int numSliverLoops;

   /** Exact predicate evaluations decided by the symbolic perturbation
    * (informational). */
   public int numDegenerate;

   /** Total number of faces of the two input meshes. */
   public int numInputFaces;

   /** Number of faces of the result. */
   public int numOutputFaces;

   /** Triangles of the result whose minimum altitude is below the quality
    * tolerance, or -1 if quality checking is disabled. */
   public int numBadTriangles = -1;

   /** Well-conditioned triangles of the result with an opposite-facing
    * well-conditioned triangle within the quality tolerance (zero-thickness
    * sheets), or -1 if quality checking is disabled. */
   public int numSheetTriangles = -1;

   /** Run time of the operation, in seconds. */
   public double time;

   /** Exception thrown by the engine, if any. */
   public RuntimeException exception;

   /** Engine counters, for diagnostics. */
   String myCounts = "";

   /**
    * Returns the engine's internal counters as a string, for diagnostics.
    *
    * @return engine counters
    */
   public String getEngineCounts() {
      return myCounts;
   }

   /**
    * {@inheritDoc}
    */
   public String toString() {
      StringBuilder sb = new StringBuilder();
      sb.append (status);
      sb.append (" closed=" + isClosed + " manifold=" + isManifold);
      sb.append (" invariantErrors=" + numInvariantErrors);
      sb.append (" faces=" + numInputFaces + "->" + numOutputFaces);
      if (numOpenLevelConflicts > 0 || numOpenLevelRanges > 0) {
         sb.append (" openConflicts=" + numOpenLevelConflicts);
         sb.append (" openRanges=" + numOpenLevelRanges);
      }
      sb.append (" reconBad=" + numReconRemainingBad);
      if (numBadTriangles >= 0) {
         sb.append (" bad=" + numBadTriangles);
         sb.append (" sheet=" + numSheetTriangles);
      }
      sb.append (String.format (" time=%.4fs", time));
      if (exception != null) {
         sb.append (" exception=" + exception);
      }
      return sb.toString();
   }
}
