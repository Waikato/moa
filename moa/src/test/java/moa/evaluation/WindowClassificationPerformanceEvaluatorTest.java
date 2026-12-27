package moa.evaluation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yahoo.labs.samoa.instances.InstancesHeader;
import java.util.Random;
import moa.core.Measurement;
import org.junit.Test;

public class WindowClassificationPerformanceEvaluatorTest {

    private static final double[] ABSTAIN = {0, 0};
    private static final double[] PREDICT = {0.2, 0.8};

    private static double measurement(WindowClassificationPerformanceEvaluator evaluator, String name) {
        for (Measurement m : evaluator.getPerformanceMeasurements()) {
            if (m.getName().equals(name)) {
                return m.getValue();
            }
        }
        throw new AssertionError("missing measurement " + name);
    }

    private static WindowClassificationPerformanceEvaluator evaluator(int width) {
        WindowClassificationPerformanceEvaluator evaluator = new WindowClassificationPerformanceEvaluator();
        evaluator.abstentionsOption.set();
        evaluator.widthOption.setValue(width);
        evaluator.reset(2);
        return evaluator;
    }

    @Test
    public void countsTotalAndWindowAbstentions() {
        InstancesHeader header = BasicClassificationPerformanceEvaluatorTest.header();
        WindowClassificationPerformanceEvaluator evaluator = evaluator(2);
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 0), ABSTAIN);
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 1), ABSTAIN);
        assertEquals(2.0, measurement(evaluator, "abstentions"), 0.0);
        assertEquals(2.0, measurement(evaluator, "abstentions (window)"), 0.0);
    }

    @Test
    public void windowCountDropsOldAbstentions() {
        InstancesHeader header = BasicClassificationPerformanceEvaluatorTest.header();
        WindowClassificationPerformanceEvaluator evaluator = evaluator(2);
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 0), ABSTAIN);
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 1), PREDICT);
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 1), PREDICT);
        assertEquals(1.0, measurement(evaluator, "abstentions"), 0.0);
        assertEquals(0.0, measurement(evaluator, "abstentions (window)"), 0.0);
    }

    private static WindowClassificationPerformanceEvaluator rocAucEvaluator(int width) {
        WindowClassificationPerformanceEvaluator evaluator = new WindowClassificationPerformanceEvaluator();
        evaluator.rocAucOption.set();
        evaluator.widthOption.setValue(width);
        evaluator.reset(2);
        return evaluator;
    }

    @Test
    public void rocAucIsOverTheWindow() {
        InstancesHeader header = BasicClassificationPerformanceEvaluatorTest.header();
        int width = 40;
        WindowClassificationPerformanceEvaluator evaluator = rocAucEvaluator(width);
        Random random = new Random(1);
        int n = 500;
        int[] tenths = new int[n];
        int[] trueClass = new int[n];
        for (int i = 0; i < n; i++) {
            trueClass[i] = random.nextInt(2);
            // scores with many ties; the positive class is higher in the first
            // half of the stream and lower in the second half
            int shift = i < n / 2 ? 3 * trueClass[i] : 3 * (1 - trueClass[i]);
            tenths[i] = Math.min(10, random.nextInt(8) + shift);
            evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, trueClass[i]),
                    BasicClassificationPerformanceEvaluatorTest.votes(tenths[i]));
            double expected = BasicClassificationPerformanceEvaluatorTest.pairwiseAuc(
                    tenths, trueClass, Math.max(0, i + 1 - width), i + 1);
            assertEquals(expected, evaluator.getROCAUC(), 1e-12);
            assertEquals(Math.min(i + 1, width), evaluator.auc.sortedScores.size());
        }
        // the window is after the change, so the whole-stream value is not the same
        double wholeStream = BasicClassificationPerformanceEvaluatorTest.pairwiseAuc(tenths, trueClass, 0, n);
        assertTrue(evaluator.getROCAUC() < 0.5);
        assertTrue(Math.abs(wholeStream - evaluator.getROCAUC()) > 0.1);
    }

    @Test
    public void rocAucIsNaNWhenTheWindowHasOneClass() {
        InstancesHeader header = BasicClassificationPerformanceEvaluatorTest.header();
        WindowClassificationPerformanceEvaluator evaluator = rocAucEvaluator(3);
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 0),
                BasicClassificationPerformanceEvaluatorTest.votes(2));
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 1),
                BasicClassificationPerformanceEvaluatorTest.votes(8));
        assertEquals(1.0, evaluator.getROCAUC(), 0.0);
        for (int i = 0; i < 3; i++) {
            evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 1),
                    BasicClassificationPerformanceEvaluatorTest.votes(8));
        }
        assertTrue(Double.isNaN(evaluator.getROCAUC()));
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 0),
                BasicClassificationPerformanceEvaluatorTest.votes(9));
        assertEquals(0.0, evaluator.getROCAUC(), 0.0);
    }

    @Test
    public void rocAucMeasurementIsNamedForTheWindow() {
        InstancesHeader header = BasicClassificationPerformanceEvaluatorTest.header();
        WindowClassificationPerformanceEvaluator evaluator = rocAucEvaluator(2);
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 0),
                BasicClassificationPerformanceEvaluatorTest.votes(2));
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 1),
                BasicClassificationPerformanceEvaluatorTest.votes(8));
        assertEquals(1.0, measurement(evaluator, "ROC AUC (window)"), 0.0);
        for (Measurement m : evaluator.getPerformanceMeasurements()) {
            assertFalse(m.getName().equals("ROC AUC (cumulative)"));
        }
    }

    @Test
    public void resetEmptiesTheRocAucWindow() {
        InstancesHeader header = BasicClassificationPerformanceEvaluatorTest.header();
        WindowClassificationPerformanceEvaluator evaluator = rocAucEvaluator(4);
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 0),
                BasicClassificationPerformanceEvaluatorTest.votes(2));
        evaluator.addResult(BasicClassificationPerformanceEvaluatorTest.example(header, 1),
                BasicClassificationPerformanceEvaluatorTest.votes(8));
        evaluator.reset();
        assertEquals(0, evaluator.auc.sortedScores.size());
        assertTrue(Double.isNaN(evaluator.getROCAUC()));
    }
}
