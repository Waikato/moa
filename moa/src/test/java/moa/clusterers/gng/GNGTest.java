/*
 *    GNGTest.java
 *
 *    @author Andres L. Suarez-Cetrulo
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 *
 */
package moa.clusterers.gng;

import com.yahoo.labs.samoa.instances.DenseInstance;
import com.yahoo.labs.samoa.instances.Instance;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Arrays;
import java.util.Random;
import junit.framework.Test;
import junit.framework.TestCase;
import junit.framework.TestSuite;
import moa.cluster.Clustering;
import moa.core.Measurement;

/**
 * Tests the {@link GNG} clusterer (topology growth, undirected edge pruning,
 * deep cloning, cycle-free serialization on large graphs, non-finite input
 * filtering, and MOA clustering outputs).
 *
 * @author Andres L. Suarez-Cetrulo
 * @version $Revision: 2 $
 */
public class GNGTest extends TestCase {

    public GNGTest(String name) {
        super(name);
    }

    private static Instance makeInstance(double x, double y, double cls) {
        return new DenseInstance(1.0, new double[] { x, y, cls });
    }

    private static void assertUndirectedGraphInvariants(GNG gng) {
        for (GUnit u : gng.getS()) {
            assertTrue("No isolated unit should remain in S", u.neighbors.size() > 0);
            for (GEdge e : u.neighbors) {
                GUnit other = (e.p0 == u) ? e.p1 : e.p0;
                assertTrue("Edge endpoint must belong to S", gng.getS().contains(other));
                assertTrue("Edge must exist on both endpoints", other.neighbors.contains(e));
            }
        }
    }

    public void testGrowthAndPruning() {
        GNG gng = new GNG();
        gng.lambdaOption.setValue(5);
        gng.maxAgeOption.setValue(10);
        gng.stoppingCriteriaOption.setValue(50);
        gng.classAsAttributeOption.set();
        gng.setKeepReceivedPatterns(false);
        gng.resetLearning();

        for (int i = 0; i < 60; i++) {
            double x = (i % 2 == 0) ? 0.1 * (i % 5) : 10.0 + 0.1 * (i % 5);
            double y = (i % 3) * 0.2;
            gng.trainOnInstanceImpl(makeInstance(x, y, i % 2));
        }

        assertEquals(60L, gng.getInstancesSeen());
        assertTrue("Expected prototypes to be created", gng.getNumberOfPrototypesCreated() > 0);
        assertTrue("Expected at least 2 active units", gng.getS().size() >= 2);
        assertUndirectedGraphInvariants(gng);
    }

    public void testDeepCloneIndependence() {
        GNG gng = new GNG();
        gng.lambdaOption.setValue(5);
        gng.maxAgeOption.setValue(20);
        gng.classAsAttributeOption.set();
        gng.resetLearning();

        for (int i = 0; i < 20; i++) {
            gng.trainOnInstanceImpl(makeInstance(i * 0.5, i * 0.25, i % 2));
        }

        GNG copy = gng.clone();
        assertNotSame(gng, copy);
        assertEquals(gng.getS().size(), copy.getS().size());
        for (int i = 0; i < gng.getS().size(); i++) {
            assertNotSame(gng.getS().get(i), copy.getS().get(i));
            assertNotSame(gng.getS().get(i).w, copy.getS().get(i).w);
        }

        double before = copy.getS().get(0).w[0];
        gng.getS().get(0).w[0] += 999.0;
        assertEquals(before, copy.getS().get(0).w[0], 0.0);
    }

    public void testLargeGraphSerializationAndCopyNoStackOverflow() throws Exception {
        GNG gng = new GNG();
        gng.lambdaOption.setValue(2);
        gng.maxAgeOption.setValue(500);
        gng.stoppingCriteriaOption.setValue(Integer.MAX_VALUE);
        gng.classAsAttributeOption.set();
        gng.setKeepReceivedPatterns(false);
        gng.resetLearning();

        Random rng = new Random(19L);
        for (int i = 0; i < 2200; i++) {
            gng.trainOnInstanceImpl(makeInstance(rng.nextGaussian(), rng.nextGaussian(), i % 2));
        }
        assertTrue("Expected > 1000 connected GNG units", gng.getS().size() > 1000);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bos)) {
            oos.writeObject(gng);
        }
        GNG restored;
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray()))) {
            restored = (GNG) ois.readObject();
        }

        GNG moaCopy = (GNG) gng.copy();

        assertEquals(gng.getInstancesSeen(), restored.getInstancesSeen());
        assertEquals(gng.getS().size(), restored.getS().size());
        assertEquals(gng.getS().size(), moaCopy.getS().size());
        assertUndirectedGraphInvariants(restored);
        assertUndirectedGraphInvariants(moaCopy);

        // Post-deserialization updates must match bit-for-bit
        for (int i = 0; i < 50; i++) {
            Instance sample = makeInstance(rng.nextGaussian(), rng.nextGaussian(), i % 2);
            gng.trainOnInstanceImpl(sample);
            restored.trainOnInstanceImpl(sample);
            moaCopy.trainOnInstanceImpl(sample);
        }
        for (int i = 0; i < gng.getS().size(); i++) {
            assertTrue(Arrays.equals(gng.getS().get(i).w, restored.getS().get(i).w));
            assertTrue(Arrays.equals(gng.getS().get(i).w, moaCopy.getS().get(i).w));
        }
    }

    public void testNonFiniteAndMissingValuesSkipped() {
        GNG clean = new GNG();
        clean.lambdaOption.setValue(5);
        clean.maxAgeOption.setValue(50);
        clean.classAsAttributeOption.set();
        clean.setKeepReceivedPatterns(false);
        clean.resetLearning();

        GNG noisy = clean.clone();

        // Leading NaN / Inf instances must not initialize units or increment counter
        noisy.trainOnInstanceImpl(makeInstance(Double.NaN, 1.0, 0.0));
        noisy.trainOnInstanceImpl(makeInstance(1.0, Double.POSITIVE_INFINITY, 0.0));
        assertEquals(0L, noisy.getInstancesSeen());
        assertEquals(0, noisy.getS().size());

        Random rng = new Random(23L);
        for (int i = 0; i < 80; i++) {
            Instance inst = makeInstance(rng.nextGaussian(), rng.nextGaussian(), i % 2);
            clean.trainOnInstanceImpl(inst);
            noisy.trainOnInstanceImpl(inst);
            if (i % 10 == 0) {
                noisy.trainOnInstanceImpl(makeInstance(Double.NaN, 0.5, 0.0));
                noisy.trainOnInstanceImpl(makeInstance(0.5, Double.NEGATIVE_INFINITY, 1.0));
                noisy.trainOnInstanceImpl(makeInstance(0.5, 0.5, Double.NaN));
            }
        }

        assertEquals(clean.getInstancesSeen(), noisy.getInstancesSeen());
        assertEquals(clean.getS().size(), noisy.getS().size());
        for (int i = 0; i < clean.getS().size(); i++) {
            assertTrue(Arrays.equals(clean.getS().get(i).w, noisy.getS().get(i).w));
        }
    }

    public void testClusteringResultVotesAndMeasurements() {
        GNG gng = new GNG();
        gng.lambdaOption.setValue(5);
        gng.maxAgeOption.setValue(50);
        gng.setKeepReceivedPatterns(false);
        gng.resetLearning();

        for (int i = 0; i < 40; i++) {
            gng.trainOnInstanceImpl(makeInstance(i * 0.1, i * 0.2, i % 2));
        }

        Clustering result = gng.getClusteringResult();
        assertNotNull(result);
        assertEquals(gng.getS().size(), result.size());

        double[] votes = gng.getVotesForInstance(makeInstance(0.5, 1.0, 0.0));
        assertNotNull(votes);
        assertEquals(gng.getS().size(), votes.length);

        double[] nanVotes = gng.getVotesForInstance(makeInstance(Double.NaN, 1.0, 0.0));
        assertEquals(gng.getS().size(), nanVotes.length);

        Measurement[] measurements = gng.getModelMeasurements();
        assertNotNull(measurements);
        assertTrue(measurements.length >= 3);

        StringBuilder desc = new StringBuilder();
        gng.getModelDescription(desc, 0);
        assertTrue(desc.toString().contains("Growing Neural Gas"));
    }

    public void testMaxNodesCapsInsertionWhileContinuingPrototypeAdaptation() {
        GNG gng = new GNG();
        gng.lambdaOption.setValue(5);
        gng.maxAgeOption.setValue(200);
        gng.stoppingCriteriaOption.setValue(Integer.MAX_VALUE);
        gng.maxNodesOption.setValue(6);
        gng.classAsAttributeOption.set();
        gng.setKeepReceivedPatterns(false);
        gng.resetLearning();

        for (int i = 0; i < 45; i++) {
            gng.trainOnInstanceImpl(makeInstance(0.1 * (i % 7), 0.2 * (i % 5), i % 2));
        }
        assertEquals("Active units must be capped at maxNodes", 6, gng.getS().size());

        double[][] before = new double[gng.getS().size()][];
        for (int i = 0; i < before.length; i++) {
            before[i] = gng.getS().get(i).w.clone();
        }

        for (int i = 0; i < 20; i++) {
            gng.trainOnInstanceImpl(makeInstance(100.0 + 0.1 * i, 100.0 + 0.1 * i, i % 2));
        }
        assertTrue("Active units must remain <= maxNodes", gng.getS().size() <= 6);

        boolean moved = false;
        for (int i = 0; i < gng.getS().size() && i < before.length; i++) {
            if (gng.getS().get(i).w[0] > before[i][0] + 1.0) {
                moved = true;
                break;
            }
        }
        assertTrue("Existing GNG units must continue adapting after reaching maxNodes", moved);
    }

    public void testStoppingCriteriaPreservedAndEdgeReferenceIdentity() {
        GNG gng = new GNG();
        gng.lambdaOption.setValue(5);
        gng.stoppingCriteriaOption.setValue(3);
        gng.classAsAttributeOption.set();
        gng.setKeepReceivedPatterns(false);
        gng.resetLearning();
        assertEquals("resetLearning must preserve explicit stoppingCriteria when -p and -q are unset",
                3, gng.stoppingCriteriaOption.getValue());

        gng.trainOnInstanceImpl(makeInstance(1.0, 2.0, 0.0));
        gng.trainOnInstanceImpl(makeInstance(1.0, 2.0, 0.0));
        assertEquals("Identical initial pattern must not create duplicate second seed", 1, gng.getS().size());
        gng.trainOnInstanceImpl(makeInstance(3.0, 4.0, 1.0));
        assertEquals("Distinct pattern must create second seed", 2, gng.getS().size());

        GUnit uA = new GUnit(new double[] { 5.0, 5.0 }, 0);
        GUnit uB = new GUnit(new double[] { 5.0, 5.0 }, 0);
        GUnit uC = new GUnit(new double[] { 6.0, 6.0 }, 0);
        uC.addNeighbor(uA);
        uC.addNeighbor(uB);
        assertEquals(2, uC.neighbors.size());

        uC.removeNeighbor(uB);
        assertEquals("Removing uB must not remove edge to distinct node uA with equal weights",
                1, uC.neighbors.size());
        assertEquals(1, uA.neighbors.size());
        assertEquals(0, uB.neighbors.size());
        assertSame(uA.neighbors.get(0), uC.neighbors.get(0));
    }

    public static Test suite() {
        return new TestSuite(GNGTest.class);
    }

    public static void main(String[] args) {
        junit.textui.TestRunner.run(suite());
    }
}
