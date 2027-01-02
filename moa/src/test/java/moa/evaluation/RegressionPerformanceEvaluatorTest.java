package moa.evaluation;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.yahoo.labs.samoa.instances.Attribute;
import com.yahoo.labs.samoa.instances.DenseInstance;
import com.yahoo.labs.samoa.instances.Instance;
import com.yahoo.labs.samoa.instances.Instances;
import com.yahoo.labs.samoa.instances.InstancesHeader;

import moa.core.InstanceExample;
import moa.core.Measurement;

public class RegressionPerformanceEvaluatorTest {

    private static final double EPS = 1e-9;

    private static void checkRelativeMeasures(RegressionPerformanceEvaluator evaluator) {
        List<Attribute> attributes = new ArrayList<Attribute>();
        attributes.add(new Attribute("x"));
        attributes.add(new Attribute("y"));
        Instances data = new Instances("test", attributes, 0);
        data.setClassIndex(1);
        InstancesHeader header = new InstancesHeader(data);

        // The means of the earlier targets are 10 and 12, so the baseline errors are 0, 4 and 0.
        double[] y = {10, 14, 12};
        double[] predicted = {10, 12, 12};
        evaluator.reset();
        for (int i = 0; i < y.length; i++) {
            Instance instance = new DenseInstance(1.0, new double[]{0.0, y[i]});
            instance.setDataset(header);
            evaluator.addResult(new InstanceExample(instance), new double[]{predicted[i]});
        }

        Measurement[] measurements = evaluator.getPerformanceMeasurements();
        assertEquals(0.75, Measurement.getMeasurementNamed("coefficient of determination", measurements).getValue(), EPS);
        assertEquals(0.5, Measurement.getMeasurementNamed("relative mean absolute error", measurements).getValue(), EPS);
        assertEquals(0.5, Measurement.getMeasurementNamed("relative root mean squared error", measurements).getValue(), EPS);
    }

    @Test
    public void testRelativeMeasuresBasic() {
        checkRelativeMeasures(new BasicRegressionPerformanceEvaluator());
    }

    @Test
    public void testRelativeMeasuresWindow() {
        checkRelativeMeasures(new WindowRegressionPerformanceEvaluator());
    }
}
