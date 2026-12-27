package moa.evaluation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.yahoo.labs.samoa.instances.Attribute;
import com.yahoo.labs.samoa.instances.DenseInstance;
import com.yahoo.labs.samoa.instances.Instance;
import com.yahoo.labs.samoa.instances.Instances;
import com.yahoo.labs.samoa.instances.InstancesHeader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import moa.core.Example;
import moa.core.InstanceExample;
import org.junit.Test;

public class BasicClassificationPerformanceEvaluatorTest {

    /** Two-class stream header: one numeric attribute and the class. */
    static InstancesHeader header() {
        ArrayList<Attribute> attributes = new ArrayList<Attribute>();
        attributes.add(new Attribute("x"));
        attributes.add(new Attribute("class", Arrays.asList("a", "b")));
        Instances instances = new Instances("test", attributes, 0);
        instances.setClassIndex(1);
        return new InstancesHeader(instances);
    }

    static Example<Instance> example(InstancesHeader header, double trueClass) {
        Instance inst = new DenseInstance(1.0, new double[]{0.0, trueClass});
        inst.setDataset(header);
        return new InstanceExample(inst);
    }

    /** Votes that give the positive class (index 1) the score {@code tenths / 10}. */
    static double[] votes(int tenths) {
        return new double[]{10 - tenths, tenths};
    }

    /**
     * ROC AUC of the instances {@code from} (inclusive) to {@code to}
     * (exclusive), from all pairs of a positive and a negative: 1 for a
     * positive with the higher score, 0.5 for a tie.
     */
    static double pairwiseAuc(int[] tenths, int[] trueClass, int from, int to) {
        double wins = 0.0;
        double pairs = 0.0;
        for (int i = from; i < to; i++) {
            for (int j = from; j < to; j++) {
                if (trueClass[i] == 1 && trueClass[j] == 0) {
                    pairs += 1.0;
                    if (tenths[i] > tenths[j]) {
                        wins += 1.0;
                    } else if (tenths[i] == tenths[j]) {
                        wins += 0.5;
                    }
                }
            }
        }
        return pairs == 0.0 ? Double.NaN : wins / pairs;
    }

    static double measurement(BasicClassificationPerformanceEvaluator evaluator, String name) {
        for (moa.core.Measurement m : evaluator.getPerformanceMeasurements()) {
            if (m.getName().equals(name)) {
                return m.getValue();
            }
        }
        throw new AssertionError("missing measurement " + name);
    }

    @Test
    public void rocAucIsOverTheWholeStream() {
        InstancesHeader header = header();
        BasicClassificationPerformanceEvaluator evaluator = new BasicClassificationPerformanceEvaluator();
        evaluator.rocAucOption.set();
        evaluator.reset(2);
        Random random = new Random(1);
        int n = 300;
        int[] tenths = new int[n];
        int[] trueClass = new int[n];
        for (int i = 0; i < n; i++) {
            trueClass[i] = random.nextInt(2);
            // scores with many ties, and higher for the positive class
            tenths[i] = Math.min(10, random.nextInt(8) + 3 * trueClass[i]);
            evaluator.addResult(example(header, trueClass[i]), votes(tenths[i]));
            double expected = pairwiseAuc(tenths, trueClass, 0, i + 1);
            assertEquals(expected, evaluator.getROCAUC(), 1e-12);
        }
        assertEquals(n, evaluator.auc.sortedScores.size());
        assertEquals(evaluator.getROCAUC(), measurement(evaluator, "ROC AUC (cumulative)"), 0.0);
    }

    @Test
    public void rocAucIsNotKeptByDefault() {
        InstancesHeader header = header();
        BasicClassificationPerformanceEvaluator evaluator = new BasicClassificationPerformanceEvaluator();
        evaluator.reset(2);
        evaluator.addResult(example(header, 0), votes(2));
        evaluator.addResult(example(header, 1), votes(8));
        assertNull(evaluator.auc);
        assertTrue(Double.isNaN(evaluator.getROCAUC()));
        for (moa.core.Measurement m : evaluator.getPerformanceMeasurements()) {
            assertFalse(m.getName().startsWith("ROC AUC"));
        }
    }

    @Test
    public void equalVotesAreAbstentions() {
        assertTrue(BasicClassificationPerformanceEvaluator.isAbstention(new double[0], 2));
        assertTrue(BasicClassificationPerformanceEvaluator.isAbstention(new double[]{0, 0, 0}, 3));
        assertTrue(BasicClassificationPerformanceEvaluator.isAbstention(new double[]{0.5, 0.5}, 2));
        assertFalse(BasicClassificationPerformanceEvaluator.isAbstention(new double[]{0.4, 0.6}, 2));
    }

    @Test
    public void shortVotesArePaddedBeforeComparing() {
        // only class 0 seen: [n] is [n, 0], a confident prediction
        assertFalse(BasicClassificationPerformanceEvaluator.isAbstention(new double[]{5}, 2));
        assertFalse(BasicClassificationPerformanceEvaluator.isAbstention(new double[]{0, 3}, 3));
        assertTrue(BasicClassificationPerformanceEvaluator.isAbstention(new double[]{0}, 2));
        assertTrue(BasicClassificationPerformanceEvaluator.isAbstention(new double[]{1}, 1));
    }

    @Test
    public void countsAbstentionsInTotal() {
        InstancesHeader header = header();
        BasicClassificationPerformanceEvaluator evaluator = new BasicClassificationPerformanceEvaluator();
        evaluator.abstentionsOption.set();
        evaluator.reset(2);
        evaluator.addResult(example(header, 0), new double[]{0, 0});
        evaluator.addResult(example(header, 1), new double[]{0.2, 0.8});
        evaluator.addResult(example(header, 1), new double[]{1, 1});
        assertEquals(3.0, evaluator.getTotalWeightObserved(), 0.0);
        assertEquals(2.0, evaluator.getAbstentions(), 0.0);
    }

    @Test
    public void abstentionIsReportedAsMeasurement() {
        InstancesHeader header = header();
        BasicClassificationPerformanceEvaluator evaluator = new BasicClassificationPerformanceEvaluator();
        evaluator.abstentionsOption.set();
        evaluator.reset(2);
        evaluator.addResult(example(header, 0), new double[0]);
        double reported = Double.NaN;
        for (moa.core.Measurement m : evaluator.getPerformanceMeasurements()) {
            if (m.getName().equals("abstentions")) {
                reported = m.getValue();
            }
        }
        assertEquals(1.0, reported, 0.0);
    }

    @Test
    public void abstentionsAreNotCountedByDefault() {
        InstancesHeader header = header();
        BasicClassificationPerformanceEvaluator evaluator = new BasicClassificationPerformanceEvaluator();
        evaluator.reset(2);
        evaluator.addResult(example(header, 0), new double[]{0, 0});
        assertEquals(0.0, evaluator.getAbstentions(), 0.0);
        for (moa.core.Measurement m : evaluator.getPerformanceMeasurements()) {
            assertFalse(m.getName().startsWith("abstentions"));
        }
    }
}
