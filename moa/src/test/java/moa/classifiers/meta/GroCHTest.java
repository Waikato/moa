/*
 *    GroCHTest.java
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
package moa.classifiers.meta;

import com.yahoo.labs.samoa.instances.Attribute;
import com.yahoo.labs.samoa.instances.Instance;
import com.yahoo.labs.samoa.instances.InstancesHeader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import junit.framework.Test;
import junit.framework.TestCase;
import junit.framework.TestSuite;
import moa.capabilities.CapabilitiesHandler;
import moa.capabilities.ImmutableCapabilities;
import moa.streams.generators.AgrawalGenerator;
import moa.streams.generators.SEAGenerator;

/**
 * Integration tests for {@link GroCH} covering default out-of-the-box options,
 * silent default console output, event-log suppression, Euclidean and both
 * Mahalanobis branches across drifts and recurring concept retrievals,
 * RDDM/ADDM/HDDM and warning-less detectors, multi-classifier group eviction
 * policies, lossless chunked topology buffering, and model serialization.
 *
 * @author Andres L. Suarez-Cetrulo
 * @version $Revision: 2 $
 */
public class GroCHTest extends TestCase {

    public GroCHTest(String name) {
        super(name);
    }

    private static AgrawalGenerator buildAgrawal(int function, int seed) {
        AgrawalGenerator gen = new AgrawalGenerator();
        gen.functionOption.setValue(function);
        gen.instanceRandomSeedOption.setValue(seed);
        gen.balanceClassesOption.set();
        gen.prepareForUse();
        return gen;
    }

    private static File writeTempArff(InstancesHeader header, List<Instance> rows) throws IOException {
        File tmp = File.createTempFile("groch_pretrain_", ".arff");
        tmp.deleteOnExit();
        try (FileWriter fw = new FileWriter(tmp, StandardCharsets.UTF_8)) {
            fw.write("@relation groch_test\n\n");
            for (int a = 0; a < header.numAttributes(); a++) {
                Attribute attr = header.attribute(a);
                fw.write("@attribute attr" + a + " ");
                if (attr.isNominal()) {
                    List<String> vals = attr.getAttributeValues();
                    fw.write("{");
                    for (int v = 0; v < vals.size(); v++) {
                        if (v > 0) {
                            fw.write(",");
                        }
                        fw.write(vals.get(v));
                    }
                    fw.write("}\n");
                } else {
                    fw.write("numeric\n");
                }
            }
            fw.write("\n@data\n");
            for (Instance inst : rows) {
                for (int a = 0; a < header.numAttributes(); a++) {
                    if (a > 0) {
                        fw.write(",");
                    }
                    Attribute attr = header.attribute(a);
                    if (inst.isMissing(a)) {
                        fw.write("?");
                    } else if (attr.isNominal()) {
                        fw.write(attr.getAttributeValues().get((int) inst.value(a)));
                    } else {
                        fw.write(Double.toString(inst.value(a)));
                    }
                }
                fw.write("\n");
            }
        }
        return tmp;
    }

    private void runStreamSmoke(GroCH learner, int numInstances) {
        SEAGenerator stream = new SEAGenerator();
        stream.prepareForUse();

        learner.setModelContext(stream.getHeader());
        learner.prepareForUse();

        for (int i = 0; i < numInstances; i++) {
            Instance inst = stream.nextInstance().getData();
            double[] votes = learner.getVotesForInstance(inst);
            assertNotNull("Votes must not be null at step " + i, votes);
            learner.trainOnInstance(inst);
        }
        assertTrue("measureByteSize must not throw", learner.measureByteSize() >= -1);
    }

    public void testUntouchedDefaultOptionsDriftRecurrenceAndCopy() {
        AgrawalGenerator c1 = buildAgrawal(1, 1);
        AgrawalGenerator c3 = buildAgrawal(3, 2);

        // Zero option overrides: exercises default -s Mahalanobis, -v "1 matrix only", -o "-1;-1", -d DDM, -V 0
        GroCH learner = new GroCH();
        assertEquals("Default consoleLogLevel (-V) must be 0 (silent)", 0, learner.consoleLogLevelOption.getValue());
        learner.setModelContext(c1.getHeader());
        learner.prepareForUse();

        for (int i = 1; i <= 4000; i++) {
            AgrawalGenerator src = ((i - 1) / 1000) % 2 == 0 ? c1 : c3;
            Instance inst = src.nextInstance().getData().copy();
            // Inject constant attribute and occasional missing value (?)
            inst.setValue(4, 1.0);
            if (i % 250 == 0) {
                inst.setValue(0, Double.NaN);
            }
            assertNotNull(learner.getVotesForInstance(inst));
            learner.trainOnInstance(inst);
        }

        assertTrue("Default GroCH must detect at least one drift on alternating Agrawal concepts", learner.lastDriftOn > 0L);
        assertTrue("Default GroCH must populate Concept History", learner.CH != null && learner.CH.size() > 0);
        GroCH copy = (GroCH) learner.copy();
        assertNotNull(copy);
        assertEquals(learner.instancesSeen, copy.instancesSeen);
    }

    public void testDefaultSilentConsoleAndEventLogDisabled() {
        File defaultLog = new File("./GroCH_events_log.txt");
        if (defaultLog.exists()) {
            defaultLog.delete();
        }
        GroCH learner = new GroCH();
        learner.baseLearnerOption.setValueViaCLIString("trees.HoeffdingTree");
        learner.driftDetectionMethodOption.setValueViaCLIString("RDDM -o 2.0");
        learner.distanceMetricOption.setChosenLabel("Euclidean");

        PrintStream origOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured));
            runStreamSmoke(learner, 1500);
        } finally {
            System.setOut(origOut);
        }
        assertEquals("GroCH must produce no stdout output at default -V 0", "", captured.toString().trim());
        assertFalse("Event log must be disabled by default when -e is empty", defaultLog.exists());
    }

    public void testADDMDetectorRoute() {
        GroCH learner = new GroCH();
        learner.baseLearnerOption.setValueViaCLIString("trees.HoeffdingTree");
        learner.driftDetectionMethodOption.setValueViaCLIString("ADDM -a 1.0E-5 -p 1.0E-4");
        learner.distanceMetricOption.setChosenLabel("Euclidean");
        runStreamSmoke(learner, 1500);
    }

    public void testBothMahalanobisBranchesTriggerDriftAndRecurrence() throws IOException {
        AgrawalGenerator c1 = buildAgrawal(1, 10);
        AgrawalGenerator c3 = buildAgrawal(3, 20);

        List<Instance> pre1 = new ArrayList<Instance>(300);
        List<Instance> pre2 = new ArrayList<Instance>(300);
        for (int i = 0; i < 300; i++) {
            pre1.add(c1.nextInstance().getData().copy());
            pre2.add(c3.nextInstance().getData().copy());
        }
        File arff1 = writeTempArff(c1.getHeader(), pre1);
        File arff2 = writeTempArff(c1.getHeader(), pre2);
        File evPerGroup = File.createTempFile("groch_ev_pg_", ".txt");
        File evSingle = File.createTempFile("groch_ev_sm_", ".txt");
        try {
            // Branch 1: Per-group pooled Mahalanobis ("n Matrices")
            GroCH pgLearner = new GroCH();
            pgLearner.baseLearnerOption.setValueViaCLIString("bayes.NaiveBayes");
            pgLearner.driftDetectionMethodOption.setValueViaCLIString("RDDM -n 40 -o 2.0");
            pgLearner.distanceMetricOption.setChosenLabel("Mahalanobis");
            pgLearner.numberOfMatricesOption.setChosenIndex(0);
            pgLearner.minWSizeForDriftOption.setValue(3);
            pgLearner.distThresholdOption.setValue(8.0);
            pgLearner.eventsLogFileOption.setValue(evPerGroup.getAbsolutePath());
            pgLearner.setModelContext(c1.getHeader());
            pgLearner.prepareForUse();

            c1.restart();
            c3.restart();
            for (int i = 1; i <= 4000; i++) {
                AgrawalGenerator src = ((i - 1) / 1000) % 2 == 0 ? c1 : c3;
                Instance inst = src.nextInstance().getData();
                pgLearner.getVotesForInstance(inst);
                pgLearner.trainOnInstance(inst);
            }
            String pgEvents = new String(Files.readAllBytes(evPerGroup.toPath()), StandardCharsets.ISO_8859_1);
            assertTrue("Per-group Mahalanobis must insert into CH", pgEvents.contains(";INSERTION TO GROUP "));
            assertTrue("Per-group Mahalanobis must execute RECURRING DRIFT", pgEvents.contains(";RECURRING DRIFT;"));

            // Branch 2: Global single-matrix Mahalanobis ("1 matrix only" with -n -o pretraining ARFFs)
            GroCH smLearner = new GroCH();
            smLearner.baseLearnerOption.setValueViaCLIString("bayes.NaiveBayes");
            smLearner.driftDetectionMethodOption.setValueViaCLIString("RDDM -n 40 -o 2.0");
            smLearner.distanceMetricOption.setChosenLabel("Mahalanobis");
            smLearner.numberOfMatricesOption.setChosenIndex(1);
            smLearner.initializeConceptHistoryOption.set();
            smLearner.arffToInitCHOption.setValue(arff1.getAbsolutePath() + ";" + arff2.getAbsolutePath());
            smLearner.minWSizeForDriftOption.setValue(3);
            smLearner.distThresholdOption.setValue(8.0);
            smLearner.eventsLogFileOption.setValue(evSingle.getAbsolutePath());
            smLearner.setModelContext(c1.getHeader());
            smLearner.prepareForUse();

            c1.restart();
            c3.restart();
            for (int i = 1; i <= 3000; i++) {
                AgrawalGenerator src = ((i - 1) / 1000) % 2 == 0 ? c3 : c1;
                Instance inst = src.nextInstance().getData();
                smLearner.getVotesForInstance(inst);
                smLearner.trainOnInstance(inst);
            }
            String smEvents = new String(Files.readAllBytes(evSingle.toPath()), StandardCharsets.ISO_8859_1);
            assertTrue("Single-matrix Mahalanobis must retrieve from CH", smEvents.contains(";RETRIEVAL FROM GROUP "));
            assertTrue("Single-matrix Mahalanobis must execute RECURRING DRIFT", smEvents.contains(";RECURRING DRIFT;"));
        } finally {
            arff1.delete();
            arff2.delete();
            evPerGroup.delete();
            evSingle.delete();
        }
    }

    public void testWarningLessAndHddmDetectorsOnAgrawal() {
        AgrawalGenerator c1 = buildAgrawal(1, 1);
        AgrawalGenerator c7 = buildAgrawal(7, 2);

        String[] warningLessDetectors = new String[] {
            "ADWINChangeDetector -a 0.002",
            "PageHinkleyDM -l 8.0",
            "CusumDM"
        };
        for (String detectorCli : warningLessDetectors) {
            GroCH learner = new GroCH();
            learner.baseLearnerOption.setValueViaCLIString("trees.HoeffdingTree -g 50");
            learner.driftDetectionMethodOption.setValueViaCLIString(detectorCli);
            learner.distanceMetricOption.setChosenLabel("Mahalanobis");
            learner.numberOfMatricesOption.setChosenIndex(0);
            learner.distThresholdOption.setValue(8.0);
            learner.setModelContext(c1.getHeader());
            learner.prepareForUse();

            c1.restart();
            c7.restart();
            long lastTransition = 0L;
            for (int i = 1; i <= 4000; i++) {
                AgrawalGenerator src = ((i - 1) / 1000) % 2 == 0 ? c1 : c7;
                Instance inst = src.nextInstance().getData();
                learner.getVotesForInstance(inst);
                learner.trainOnInstance(inst);
                if (learner.lastDriftOn == i && learner.active.instancesTrained <= 1) {
                    lastTransition = i;
                }
            }
            assertTrue("Expected real classifier transition with " + detectorCli, lastTransition > 1000L);
        }

        for (String hddmCli : new String[] { "HDDM_A_Test", "HDDM_W_Test" }) {
            GroCH learner = new GroCH();
            learner.baseLearnerOption.setValueViaCLIString("trees.HoeffdingTree -g 50");
            learner.driftDetectionMethodOption.setValueViaCLIString(hddmCli);
            learner.distanceMetricOption.setChosenLabel("Mahalanobis");
            learner.numberOfMatricesOption.setChosenIndex(0);
            learner.forceEarlyDriftsOption.set();
            learner.alwaysResetWarningAtEarlyDriftOption.set();
            learner.distThresholdOption.setValue(8.0);
            learner.setModelContext(c1.getHeader());
            learner.prepareForUse();

            c1.restart();
            c7.restart();
            long lastTransition = 0L;
            for (int i = 1; i <= 4000; i++) {
                AgrawalGenerator src = ((i - 1) / 1000) % 2 == 0 ? c1 : c7;
                Instance inst = src.nextInstance().getData();
                learner.getVotesForInstance(inst);
                learner.trainOnInstance(inst);
                if (learner.lastDriftOn == i && learner.active.instancesTrained <= 1) {
                    lastTransition = i;
                }
            }
            assertTrue("Expected real classifier transition with " + hddmCli, lastTransition > 1000L);
        }
    }

    public void testMaxGroupSizePoliciesChunkedBufferAndCopy() {
        AgrawalGenerator c1 = buildAgrawal(1, 11);
        AgrawalGenerator c3 = buildAgrawal(3, 22);

        for (String policy : new String[] { "FIFO", "Least Used Model" }) {
            GroCH learner = new GroCH();
            learner.baseLearnerOption.setValueViaCLIString("bayes.NaiveBayes");
            learner.driftDetectionMethodOption.setValueViaCLIString("RDDM -n 30 -o 2.0");
            learner.distanceMetricOption.setChosenLabel("Euclidean");
            learner.distThresholdOption.setValue(100000.0);
            learner.minWSizeForDriftOption.setValue(3);
            learner.maxGroupSizeOption.setValue(2);
            learner.groupReplacementPolicyOption.setChosenLabel(policy);
            learner.topologyAttributeSubsetOption.setValue("0");
            learner.topologyLearnerOption.setValueViaCLIString("GNG -l 10 -m 100 -c 2147483647 -b");
            learner.maxTopologyBufferOption.setValue(500);
            learner.setModelContext(c1.getHeader());
            learner.prepareForUse();

            c1.restart();
            c3.restart();
            for (int i = 1; i <= 4800; i++) {
                AgrawalGenerator src = ((i - 1) / 600) % 2 == 0 ? c1 : c3;
                Instance inst = src.nextInstance().getData();
                assertNotNull(learner.getVotesForInstance(inst));
                learner.trainOnInstance(inst);
                assertEquals("GNG must not retain receivedPatterns when -y is unset",
                        0, learner.topology.getLearner().getReceivedPatternsCount());
            }

            assertTrue("Concept History must contain at least one group", learner.CH.size() >= 1);
            for (int g = 0; g < learner.CH.size(); g++) {
                if (learner.CH.history.containsKey(g)) {
                    assertTrue("Group size must respect maxGroupSize (-M 2)",
                            learner.CH.getConceptsFromGroup(g).size() <= 2);
                }
            }

            GroCH serializedCopy = (GroCH) learner.copy();
            assertNotNull(serializedCopy);
            assertEquals(learner.instancesSeen, serializedCopy.instancesSeen);
            Instance probe = c1.nextInstance().getData();
            double[] origVotes = learner.getVotesForInstance(probe);
            double[] copyVotes = serializedCopy.getVotesForInstance(probe);
            assertEquals(origVotes.length, copyVotes.length);
            for (int k = 0; k < origVotes.length; k++) {
                assertEquals(origVotes[k], copyVotes[k], 1e-12);
            }
        }
    }

    public void testCapabilitiesHandlerAndMeasureByteSize() {
        GroCH learner = new GroCH();
        assertTrue("GroCH must implement CapabilitiesHandler", learner instanceof CapabilitiesHandler);
        ImmutableCapabilities caps = learner.defineImmutableCapabilities();
        assertNotNull("defineImmutableCapabilities must not return null", caps);
        long size = learner.measureByteSize();
        assertTrue("measureByteSize must return a valid long >= -1L", size >= -1L);
        StringBuilder desc = new StringBuilder();
        learner.getModelDescription(desc, 0);
        assertTrue(desc.toString().contains("GroCH"));
    }

    public static Test suite() {
        return new TestSuite(GroCHTest.class);
    }

    public static void main(String[] args) {
        junit.textui.TestRunner.run(suite());
    }
}
