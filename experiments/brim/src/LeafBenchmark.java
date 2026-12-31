import com.yahoo.labs.samoa.instances.Instance;
import moa.classifiers.Classifier;
import moa.classifiers.trees.BRIMRegressor;
import moa.core.Example;
import moa.core.Measurement;
import moa.evaluation.BasicRegressionPerformanceEvaluator;
import moa.options.ClassOption;
import moa.streams.ArffFileStream;

import java.util.Locale;

/**
 * Counts the leaves of BRIM along a stream, to show whether a memory budget lets the tree grow. Replays a run of
 * {@link PrequentialBenchmark} (same set-up and seed, so same accuracy) and prints the largest number of leaves of the
 * tree after any instance, and the estimated size of the tree (and its background tree) after the last one.
 *
 * <p>Usage: {@code java LeafBenchmark <arff> <dataset> <config> <BRIM CLI> <seed> <max instances>}, 0 for the whole
 * stream. Prints one CSV line {@code dataset,config,seed,attributes,instances,adj_r2,max_leaves,est_bytes}.</p>
 */
public class LeafBenchmark {

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--header")) {
            System.out.println("dataset,config,seed,attributes,instances,adj_r2,max_leaves,est_bytes");
            return;
        }
        String arff = args[0], dataset = args[1], config = args[2], learnerCli = args[3];
        int seed = Integer.parseInt(args[4]);
        long maxInstances = Long.parseLong(args[5]);

        ArffFileStream stream = new ArffFileStream(arff, -1);
        stream.prepareForUse();
        BRIMRegressor learner = (BRIMRegressor) ClassOption.cliStringToObject(learnerCli, Classifier.class, null);
        learner.setModelContext(stream.getHeader());
        learner.prepareForUse();
        learner.setRandomSeed(seed);
        learner.resetLearning();
        BasicRegressionPerformanceEvaluator evaluator = new BasicRegressionPerformanceEvaluator();
        evaluator.reset();

        long i = 0;
        int maxLeaves = 0;
        while (stream.hasMoreInstances() && (maxInstances == 0 || i < maxInstances)) {
            Example<Instance> example = stream.nextInstance();
            Instance instance = example.getData();
            evaluator.addResult(example, learner.getVotesForInstance(instance));
            learner.trainOnInstance(instance);
            maxLeaves = Math.max(maxLeaves, learner.getLeafNumber());
            i++;
        }
        double adjR2 = Double.NaN;
        for (Measurement m : evaluator.getPerformanceMeasurements())
            if (m.getName().equals("adjusted coefficient of determination"))
                adjR2 = m.getValue();
        System.out.println(String.format(Locale.ROOT, "%s,%s,%d,%d,%d,%.10g,%d,%d", dataset, config, seed,
                stream.getHeader().numAttributes() - 1, i, adjR2, maxLeaves, learner.estimateByteSize()));
    }
}
