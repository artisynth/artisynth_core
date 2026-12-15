/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

/**
 * Accumulating phase timer for the CSG operations of {@link
 * SurfaceMeshIntersector}, used for performance analysis (e.g., by {@link
 * SurfaceMeshIntersectorBench}). Disabled by default, in which case the
 * timing calls do nothing. Not thread safe.
 */
public class CsgProfiler {

   /**
    * Timed phases. Top-level phases are disjoint; phases whose names start
    * with a space are subsets of the preceding top-level phase.
    */
   public enum Phase {
      SETUP ("contour setup (radius, normals)"),
      BVH_BUILD ("BVH build"),
      BVH_TRAVERSE ("BVH traversal"),
      CONTOURS ("contour tracing"),
      MIP_SCAN ("mip scan (new engine)"),
      SEGMENTS ("segments, contours (new engine)"),
      LEVELS ("levels (new engine)"),
      EDGE_PIECES ("edge pieces, seams (new engine)"),
      ASSEMBLY ("face assembly (new engine)"),
      FACE_CUTS ("face cuts (incl. uncross)"),
      SUBDIVIDE ("face subdivision"),
      LABELS ("labels"),
      EDGE_SET ("kept edge set"),
      TRIANGULATE ("triangulation"),
      WELD ("short edge weld"),
      MESH_BUILD ("output mesh build"),
      MB_CLEAN ("  opposed, degenerate removal"),
      MB_SPLIT ("  non-manifold split"),
      MB_MESH ("  polygonal mesh"),
      OUT_RECON ("output recondition"),
      RC_SCAN ("  bad/marked scan"),
      RC_BUILD ("  build"),
      RC_SIMPLIFY ("  simplify marked"),
      RC_FIX ("  fix bad"),
      RC_REBUILD ("  rebuild"),
      RC_SHEETS ("  sheet cancel");

      final String myName;

      Phase (String name) {
         myName = name;
      }

      boolean isSubset() {
         return myName.startsWith (" ");
      }
   }

   static final int NUM = Phase.values().length;

   /**
    * Event counts reported with the phase times.
    */
   public enum Count {
      FILTER_FAILS ("orient3d calls failing the float filter"),
      EXACT_DIFF ("  resolved by exact differences"),
      FILTERED_D1 ("  resolved by filtered first order term"),
      FULL_EXPANSION ("  resolved by full expansion"),
      PLANE_CACHE_HITS ("exact plane orientations reused"),
      OPEN_ITER_LIMIT ("open-level redo loop at its limit");

      final String myName;

      Count (String name) {
         myName = name;
      }
   }

   static final int NUM_COUNTS = Count.values().length;
   static long[] myEvents = new long[NUM_COUNTS];

   /**
    * Adds {@code n} to the count {@code c}, if profiling is enabled.
    */
   public static void count (Count c, long n) {
      if (enabled) {
         myEvents[c.ordinal()] += n;
      }
   }

   /**
    * If true, phases are timed.
    */
   public static boolean enabled = false;

   /**
    * Set while the CSG output is reconditioned, so that MeshReconditioner
    * charges its sub-phases only for the output.
    */
   public static boolean inOutputRecon = false;

   static long[] myNanos = new long[NUM];
   static long[] myCounts = new long[NUM];

   /**
    * Returns a start time for {@link #mark}, or 0 if disabled.
    */
   public static long start() {
      return enabled ? System.nanoTime() : 0;
   }

   /**
    * Charges the time since {@code t0} to {@code phase} and returns the
    * current time, so that consecutive phases can be chained.
    */
   public static long mark (Phase phase, long t0) {
      if (!enabled) {
         return 0;
      }
      long t = System.nanoTime();
      myNanos[phase.ordinal()] += t-t0;
      myCounts[phase.ordinal()]++;
      return t;
   }

   /**
    * Like {@link #mark}, but only while the output is being reconditioned.
    */
   public static long markRecon (Phase phase, long t0) {
      return inOutputRecon ? mark (phase, t0) : t0;
   }

   /**
    * Clears all accumulated times.
    */
   public static void reset() {
      java.util.Arrays.fill (myNanos, 0);
      java.util.Arrays.fill (myCounts, 0);
      java.util.Arrays.fill (myEvents, 0);
   }

   /**
    * Returns a copy of the accumulated state, for use with {@link #restore}
    * to exclude untimed work.
    */
   public static long[][] save() {
      return new long[][] {
         myNanos.clone(), myCounts.clone(), myEvents.clone() };
   }

   public static void restore (long[][] state) {
      myNanos = state[0].clone();
      myCounts = state[1].clone();
      myEvents = state[2].clone();
   }

   /**
    * Returns a report of the accumulated phase times, as percentages of
    * {@code total} (seconds). The remainder is reported as "other".
    */
   public static String report (String title, double total, long nops) {
      StringBuilder sb = new StringBuilder();
      sb.append (String.format ("%s: %d ops, total %.3f s\n", title, nops, total));
      double sum = 0;
      for (Phase p : Phase.values()) {
         int i = p.ordinal();
         if (myCounts[i] == 0) {
            continue;
         }
         double t = myNanos[i]/1e9;
         if (!p.isSubset()) {
            sum += t;
         }
         sb.append (String.format (
            "  %-38s %8.3f s %5.1f%%\n", p.myName, t,
            total > 0 ? 100*t/total : 0));
      }
      if (total > 0) {
         sb.append (String.format (
            "  %-38s %8.3f s %5.1f%%\n", "other",
            total-sum, 100*(total-sum)/total));
      }
      boolean any = false;
      for (Count c : Count.values()) {
         long n = myEvents[c.ordinal()];
         if (n != 0 || (any && c.myName.startsWith (" "))) {
            if (!any) {
               sb.append ("  counts:\n");
               any = true;
            }
            sb.append (String.format ("  %-38s %12d\n", c.myName, n));
         }
      }
      return sb.toString();
   }
}
