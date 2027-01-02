package moa.evaluation;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.Test;

import com.yahoo.labs.samoa.instances.Attribute;
import com.yahoo.labs.samoa.instances.DenseInstance;
import com.yahoo.labs.samoa.instances.Instance;
import com.yahoo.labs.samoa.instances.Instances;
import com.yahoo.labs.samoa.instances.InstancesHeader;

import moa.core.InstanceExample;
import moa.core.Measurement;

public class RegressionPerformanceEvaluatorTest {

    /** Predicts the mean of a target far from zero, which explains none of its variance. */
    private static void checkMeanPredictor(RegressionPerformanceEvaluator evaluator) {
        List<Attribute> attributes = new ArrayList<Attribute>();
        attributes.add(new Attribute("x"));
        attributes.add(new Attribute("y"));
        Instances data = new Instances("test", attributes, 0);
        data.setClassIndex(1);
        InstancesHeader header = new InstancesHeader(data);

        Random random = new Random(1);
        evaluator.reset();
        for (int i = 0; i < 500; i++) {
            Instance instance = new DenseInstance(1.0, new double[]{0.0, 1000 + 10 * random.nextGaussian()});
            instance.setDataset(header);
            evaluator.addResult(new InstanceExample(instance), new double[]{1000});
        }

        Measurement[] measurements = evaluator.getPerformanceMeasurements();
        assertEquals(0.0, Measurement.getMeasurementNamed("coefficient of determination", measurements).getValue(), 0.05);
        assertEquals(1.0, Measurement.getMeasurementNamed("relative mean absolute error", measurements).getValue(), 0.05);
        assertEquals(1.0, Measurement.getMeasurementNamed("relative root mean squared error", measurements).getValue(), 0.05);
    }

    @Test
    public void testMeanPredictorBasic() {
        checkMeanPredictor(new BasicRegressionPerformanceEvaluator());
    }

    @Test
    public void testMeanPredictorWindow() {
        checkMeanPredictor(new WindowRegressionPerformanceEvaluator());
    }
}
