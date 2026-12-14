import com.yahoo.labs.samoa.instances.Instance;
import moa.classifiers.Classifier;
import moa.classifiers.trees.BRIMRegressor;
import moa.core.Example;
import moa.options.ClassOption;
import moa.streams.ArffFileStream;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

/**
 * Prequential (test-then-train) evaluation of a MOA regressor that records the error in consecutive windows of the
 * stream, for the analysis of the accuracy after drifts and of the worst windows (analysis/drift_recovery.py).
 *
 * <p>Usage: {@code java WindowedBenchmark <arff> <dataset> <config> <learner CLI> <seed> <window> <output.csv.gz>}</p>
 *
 * <p>Writes one CSV line per window of {@code window} instances (the last window may be shorter) to a gzipped file,
 * first as {@code <output>.tmp}, renamed when the run is complete. Each line holds the number of evaluated instances
 * and, over the window, the sums of the absolute and squared errors, of the squared deviations of the target from its
 * running mean (as {@link moa.evaluation.BasicRegressionPerformanceEvaluator} computes them, so that the windows add
 * up to the final measures of {@code PrequentialBenchmark}), and of the targets and squared targets. For BRIM, the
 * numbers of drift warnings, drifts and background tree replacements so far are added (-1 for other learners). As in
 * the evaluator, an instance without a prediction is not evaluated; a prediction that is not finite (a diverged
 * learner) makes the sums of its window infinite or NaN.</p>
 *
 * <p>The seed is set with {@link Classifier#setRandomSeed(int)}, as in {@code PrequentialBenchmark}. Time and memory are
 * not measured.</p>
 */
public class WindowedBenchmark {

    public static final String HEADER = "dataset,config,seed,end,n,sum_abs_err,sum_sq_err,sum_sq_target_err,sum_y,sum_y2,"
            + "warnings,drifts,replacements";

    public static void main(String[] args) throws Exception {
        if (args.length != 7) {
            System.err.println("Usage: WindowedBenchmark <arff> <dataset> <config> <learner CLI> <seed> <window> <output.csv.gz>");
            System.exit(1);
        }
        String arff = args[0], dataset = args[1], config = args[2], learnerCli = args[3];
        int seed = Integer.parseInt(args[4]);
        int window = Integer.parseInt(args[5]);
        File output = new File(args[6]);
        File tmp = new File(args[6] + ".tmp");

        ArffFileStream stream = new ArffFileStream(arff, -1);
        stream.prepareForUse();
        Classifier learner = (Classifier) ClassOption.cliStringToObject(learnerCli, Classifier.class, null);
        learner.setModelContext(stream.getHeader());
        learner.prepareForUse();
        // Some learners (e.g., AMRules) can only take a seed once prepared; resetLearning then applies it
        learner.setRandomSeed(seed);
        learner.resetLearning();
        BRIMRegressor brim = learner instanceof BRIMRegressor ? (BRIMRegressor) learner : null;
        Field replacements = null;
        if (brim != null) {
            replacements = BRIMRegressor.class.getDeclaredField("numReplacements");
            replacements.setAccessible(true);
        }

        try (BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(new FileOutputStream(tmp)), StandardCharsets.UTF_8))) {
            out.write(HEADER);
            out.newLine();
            long seen = 0;                  // instances read
            double sumTarget = 0, weight = 0;  // running mean of the target, as in the evaluator
            int n = 0, inWindow = 0;
            double sae = 0, sse = 0, sste = 0, sy = 0, syy = 0;
            while (stream.hasMoreInstances()) {
                Example<Instance> example = stream.nextInstance();
                Instance instance = example.getData();
                double[] votes = learner.getVotesForInstance(instance);
                if (instance.weight() > 0.0 && votes != null && votes.length > 0) {
                    double y = instance.classValue();
                    double meanTarget = weight != 0 ? sumTarget / weight : 0.0;
                    double error = y - votes[0];
                    sae += Math.abs(error);
                    sse += error * error;
                    sste += (y - meanTarget) * (y - meanTarget);
                    sy += y;
                    syy += y * y;
                    sumTarget += y;
                    weight += instance.weight();
                    n++;
                }
                learner.trainOnInstance(instance);
                seen++;
                inWindow++;
                if (inWindow == window || !stream.hasMoreInstances()) {
                    int warnings = brim != null ? brim.getNumWarnings() : -1;
                    int drifts = brim != null ? brim.getNumDrifts() : -1;
                    int replaced = brim != null ? replacements.getInt(brim) : -1;
                    out.write(String.format(Locale.ROOT, "%s,%s,%d,%d,%d,%.10g,%.10g,%.10g,%.10g,%.10g,%d,%d,%d",
                            dataset, config, seed, seen, n, sae, sse, sste, sy, syy, warnings, drifts, replaced));
                    out.newLine();
                    n = 0;
                    inWindow = 0;
                    sae = sse = sste = sy = syy = 0;
                }
            }
        }
        Files.move(tmp.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
