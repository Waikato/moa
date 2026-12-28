/*
 *    GroCH.java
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

import com.github.javacliparser.FloatOption;
import com.github.javacliparser.FlagOption;
import com.github.javacliparser.IntOption;
import com.github.javacliparser.MultiChoiceOption;
import com.github.javacliparser.StringOption;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import moa.core.DoubleVector;
import moa.core.InstanceExample;
import moa.core.Measurement;
import moa.core.StringUtils;
import moa.core.Utils;
import moa.options.ClassOption;

import weka.core.converters.ArffLoader.ArffReader;
import moa.capabilities.CapabilitiesHandler;
import moa.capabilities.Capability;
import moa.capabilities.ImmutableCapabilities;
import moa.classifiers.AbstractClassifier;
import moa.classifiers.Classifier;
import moa.classifiers.MultiClassClassifier;
import moa.classifiers.core.driftdetection.ChangeDetector;
import moa.clusterers.gng.GNG;
import moa.clusterers.gng.GUnit;
import moa.evaluation.BasicClassificationPerformanceEvaluator;
import moa.evaluation.DynamicWindowClassificationPerformanceEvaluator;
import moa.evaluation.LearningPerformanceEvaluator;
import moa.classifiers.core.driftdetection.GroCHChangeDetector;

import com.yahoo.labs.samoa.instances.Attribute;
import com.yahoo.labs.samoa.instances.Instance;
import com.yahoo.labs.samoa.instances.InstanceImpl;
import com.yahoo.labs.samoa.instances.Instances;
import com.yahoo.labs.samoa.instances.WekaToSamoaInstanceConverter;

/**
 * Growing Concept History (GroCH) meta-classifier for evolving data streams
 * with recurring concepts.
 *
 * <p>Maintains an active base classifier, a background learner trained during
 * warning windows, and a topology-based Concept History (CH) grouped using a
 * clustering topology learner (Growing Neural Gas by default) and a pluggable
 * {@link ConceptDistance} similarity metric (Mahalanobis or Euclidean).</p>
 *
 * <p>See details in:<br>
 * Andres L. Suarez-Cetrulo, Alejandro Cervantes, David Quintana (2026).
 * A growing concept history of recurring classifiers for high-frequency data streams.
 * <i>Neurocomputing</i>, 684, 133506. https://doi.org/10.1016/j.neucom.2026.133506</p>
 *
 * <p>Parameters:</p>
 * <ul>
 * <li>-l : Base classifier to train (default: {@code bayes.NaiveBayes}).</li>
 * <li>-d : Drift detection method (e.g., {@code RDDM}, {@code DDM}, {@code ADDM}).</li>
 * <li>-c : Topology clusterer (default: {@code moa.clusterers.gng.GNG}).</li>
 * <li>-s : Concept similarity metric ({@code Euclidean} or {@code Mahalanobis}).</li>
 * <li>-v : Covariance matrix modality ({@code n Matrices} or {@code 1 matrix only}).</li>
 * <li>-t : Similarity distance threshold for group matching in Concept History.</li>
 * <li>-e : Optional path for CSV event log (empty = disabled by default).</li>
 * </ul>
 *
 * <p>Note: GroCH expects structured streams with a fixed attribute schema over time.</p>
 *
 * @author Andres L. Suarez-Cetrulo
 * @version 1.0
 */
public class GroCH extends AbstractClassifier implements MultiClassClassifier, CapabilitiesHandler {

	@Override
	public String getPurposeString() {
		return "GroCH (Growing Concept History) meta-classifier for recurring concepts using topology-based Concept History (Suarez-Cetrulo et al.).";
	}

	@Override
	public ImmutableCapabilities defineImmutableCapabilities() {
		return new ImmutableCapabilities(Capability.VIEW_STANDARD, Capability.VIEW_LITE);
	}

	private static final long serialVersionUID = 1L;
	private static final AtomicInteger NEXT_TOPOLOGY_ID = new AtomicInteger(1);

	public ClassOption baseLearnerOption = new ClassOption("baseLearner", 'l',
			"Classifier to train.", Classifier.class, "bayes.NaiveBayes");

	public ClassOption driftDetectionMethodOption = new ClassOption("driftDetectionMethod", 'd',
			"Drift detection method to use.", ChangeDetector.class, "DDM");

	public FlagOption saveClassifiersOnFalseAlarmOption = new FlagOption("saveClassifiersOnFalseAlarm", 'm',
			"Should the algorithm save the classifiers in the Concept History in the case of False Alarms?");

	public FlagOption disableDriftDetectionOption = new FlagOption("disableDriftDetection", 'u',
			"Should the algorithm use drift detection? If disabled then bkg learner is also disabled.");

	public FlagOption disableRecurringDriftDetectionOption = new FlagOption("disableRecurringDriftDetection", 'r',
			"Should the algorithm save old learners to compare against in the future? If disabled then recurring concepts are not handled explicitly.");

	public IntOption defaultWindowOption = new IntOption("defaultWindow", 'D',
			"Number of rows by default in Dynamic Sliding Windows "
			+ "(Always 1 when windowResizePolicyOption == -1 [always growing during warning window]).",
			50, 1, Integer.MAX_VALUE);

	public IntOption minWindowSizeOption = new IntOption("minWindowSize", 'z',
			"Minimum window size in Dynamic Sliding Windows "
			+ "(Always 1 when windowResizePolicyOption == -1 [always growing during warning window])",
			50, 1, Integer.MAX_VALUE);

	public FlagOption disableResizingOfAllWindowsOption = new FlagOption("disableResizingOfAllWindows", 'b',
			"Should the internal evaluator windows for old learners be static (not to grow during the warning window)? "
			+ "These are not static automatically if windowResizePolicyOption == -1 [always growing during warning window].");

	public IntOption windowResizePolicyOption = new IntOption("windowResizePolicy", 'W',
			"-1 to consider all examples during the warning window (window always growing). "
			+ "-1 is default in GroCH; "
			+ "0 uses fixed windows; "
			+ "1 is default in single-pass GroCH.",
			-1, -1, 3);

	public StringOption eventsLogFileOption = new StringOption("eventsLogFile", 'e',
			"File path to export events as warnings and drifts (empty = disabled by default)", "");

	public FlagOption disableEventsLogFileOption = new FlagOption("disableEventsLogFile", 'g',
			"Should export event logs to analyze them in the future? If disabled then events are not logged.");

	public IntOption logLevelOption = new IntOption("eventsLogFileLevel", 'h',
			"0 only logs drifts; 1 logs drifts + warnings; 2 logs every data example", 1, 0, 2);

	public IntOption consoleLogLevelOption = new IntOption("consoleLogLevel", 'V',
			"Console observability log level: 0 = silent, 1 = lifecycle & drifts, 2 = CH groups & candidates, 3 = deep tree & node structures", 0, 0, 3);

	public void logConsole(int level, String message) {
		if (this.consoleLogLevelOption.getValue() >= level) {
			System.out.println(message);
		}
	}

	public String describeLearner(Classifier c) {
		if (c == null) return "null";
		try {
			if (c instanceof moa.classifiers.trees.HoeffdingTree) {
				java.lang.reflect.Field field = null;
				Class<?> clazz = c.getClass();
				while (clazz != null && field == null) {
					try {
						field = clazz.getDeclaredField("treeRoot");
					} catch (NoSuchFieldException e) {
						clazz = clazz.getSuperclass();
					}
				}
				if (field != null) {
					field.setAccessible(true);
					Object root = field.get(c);
					if (root != null) {
						java.lang.reflect.Method getDist = root.getClass().getMethod("getObservedClassDistribution");
						double[] dist = (double[]) getDist.invoke(root);
						double sum = 0;
						if (dist != null) {
							for (double d : dist) sum += d;
						}
						return "treeRoot=" + root.getClass().getSimpleName() + ", total_seen=" + (long)sum + ", dist=" + java.util.Arrays.toString(dist);
					} else {
						return "treeRoot=None, total_seen=0, dist=[]";
					}
				}
			}
		} catch (Exception e) {
			// fallback
		}
		return c.getClass().getSimpleName();
	}

	public ClassOption evaluatorOption = new ClassOption("baseClassifierEvaluator", 'f',
			"Classification performance evaluation method in each base classifier for voting.",
			LearningPerformanceEvaluator.class, "BasicClassificationPerformanceEvaluator");

	public IntOption warningWindowSizeThresholdOption = new IntOption("WarningWindowSizeThreshold", 'i',
			"Threshold for warning window size that disables a warning.", 500, 1, Integer.MAX_VALUE);
	
	public IntOption minInsertionThresholdOption = new IntOption("minInsertionThreshold", 'I',
			"An active classifier should have been trained with at least this number of examples to be inserted in the CH.",
			0, 0, Integer.MAX_VALUE);

	public IntOption maxGroupSizeOption = new IntOption("maxGroupSize", 'M',
			"Max number of classifiers allowed in group of the History.", 1, 1, Integer.MAX_VALUE);
	
	
    public IntOption periodBetweenDriftsOption = new IntOption("periodBetweenDrifts", 'O', "Size of the environments.", 1000000000, 1, Integer.MAX_VALUE);
	
    public IntOption insertionPeriodOption = new IntOption("insertionPeriod", 'N', "Max size of the environments in CH.", 1000000000, 1, Integer.MAX_VALUE);
	
	public FlagOption alwaysInsertClassifiersOption = new FlagOption("alwaysInsertClassifiers", 'A',
			"Should the classifiers be inserted in a group even if the retrieval is from the same group and the retrieved performs better?.");
		
	public MultiChoiceOption groupReplacementPolicyOption = new MultiChoiceOption("groupReplacementPolicy", 'P', 
	    		"Policy to replace a classifier from the Concept History Group when this reaches its maximum size.", 
	    		new String[]{"FIFO", "Least Used Model" //, "LRU", "Greatest Error Out"
	    				}, new String[]{"First In First Out", "Least Used Model. If equal, First In First Out." //, "Least Recently Used", "GreatestErrorOut"
	    						}, 0);
	
	public MultiChoiceOption priorityOfRecurringClassifiersOption = new MultiChoiceOption("priorityOfRecurringClassifiers", 'G', 
    		"Policy to replace a classifier from the Concept History Group when this reaches its maximum size.", 
    		new String[]{"Old", "New"}, new String[]{"Prioritise old", "Prioritise new"}, 1);
	// old works well using LUM (to avoid reusing new models that are as good as old models that we keep), and 'new' makes sense for FIFO.

	public FloatOption distThresholdOption = new FloatOption("distThreshold", 't',
			"Max distance allowed between topologies to be considered part of the same group. "
			+ "This value should change depending on the distance metric used, and the subset of attributes for concept similarity", 
			1.0, Float.MIN_VALUE, Float.MAX_VALUE);
	
    public MultiChoiceOption distanceMetricOption = new MultiChoiceOption("distanceMetric", 's', 
    		"Distance metric for concept similarity.", new String[]{"Euclidean", "Mahalanobis"}, 
    		new String[]{"Linear Euclidean distance.", "Correlation-based"}, 1);
	
    public MultiChoiceOption numberOfMatricesOption = new MultiChoiceOption("numberOfMatrices", 'v', 
    		"Should we have a matrix per Concept or a single matrix to escale distances? "
    		+ "(Only applicable when using Mahalanobis distances).", 
    		new String[]{"n Matrices", "1 matrix only"}, 
    		new String[]{"A matrix per group", "Common to all groups"}, 1);
	
	public IntOption minTopologySizeForDriftOption = new IntOption("minTopologySizeForDrift", 'a',
			"Minimum number of prototypes created before allowing a drift.", 1, 1, Integer.MAX_VALUE);
	
	public IntOption minWSizeForDriftOption = new IntOption("minWSizeForDrift", 'w',
			"Minimum number of instances in warning window W before allowing a drift.",
			20, 1, Integer.MAX_VALUE);
	
	public FlagOption updateGroupTopologiesOption = new FlagOption("updateGroupTopologies", 'j',
			"Should the topologies of groups be updated when inserting a new classifier into them? If disabled these won't be updated.");
	
	public StringOption topologyAttributeSubsetOption = new StringOption("topologyAttributeSubset", 'k', 
			"Subset of the attribute set applied to group concepts in the history, as a comma separated list "
			+ "(without spaces) of zero-indexed positional integers.", "-1,-1");
	
	public FlagOption disableTopologyLearnerOption = new FlagOption("disableTopologyLearner", 'q',
			"Should the learner for topology summaries be disabled?");
	
	public FlagOption trainOnlineFlagOption = new FlagOption("trainOnlineFlag", 'H',
			"Should the topology be trained on the go or only when a drift is detected?");

	public IntOption maxTopologyBufferOption = new IntOption("maxTopologyBuffer", 'X',
			"Maximum buffered instances before chunk-flushing into the topology learner when -H is unset (0 = flush only on drift).",
			2000, 0, Integer.MAX_VALUE);

	public ClassOption topologyLearnerOption = new ClassOption("topologyLearner", 'c', "Clusterer to train.", GNG.class,
			"GNG -l 50 -m 200 -a 0.5 -d 0.995 -e 0.2 -n 0.006 -c " + Integer.MAX_VALUE + " -b");
	
	public FlagOption multiPassTopologyTrainingOption = new FlagOption("multiPassTopologyTraining", 'y', 
			 "Should the topology training be one-pass, or to have training epochs until an stopping criteria is met? (instances only feed once)");
	
	public FlagOption multiClusterOption = new FlagOption("multiCluster", 'Y', 
			 "If selected, all groups with a topology inside the distance theshold are considered for Concept Similarity in a retrieval and not only the nearest one.");
	
	public FlagOption insertExamplesOnlyOption = new FlagOption("InsertExamplesOnly", 'Q', 
			 "If selected, groups will have a single classifier only and will send their training instances to it.");
	
	public FlagOption initializeConceptHistoryOption = new FlagOption("initializeConceptHistory", 'n',
			"The Concept History is initialized with pre-defined sets.");
	
	public StringOption arffToInitCHOption = new StringOption("arrfsToInitializeCH",'o',
			"ARFF files with identical feature set to main dataset, "
			+ "to initialize the Concept History and/or the Mahalanobis covariance matrix (if the option for a single matrix is selected). "
			+ "Paths in order (e.g. first will be group 1), separated by /';/'. "
			+ "Each file will initialize a group with a topology and a classifier trained with the totality of its data.", 
			"-1;-1");  // "/some/where/file1.arff;/some/where/file2.arff;/some/where/file3.arff;/some/where/file4.arff"
	
	public FlagOption endOfWarningAfterWarningZoneOption = new FlagOption("endOfWarningAfterWarningZone", 'E', 
			"If this is ticked, for drift detectors that support warning zones, GroCH's warning window will finish simultaneously with the detector's warning zone.");

	public FlagOption alwaysResetWarningAtEarlyDriftOption = new FlagOption("alwaysResetWarningAtEarlyDriftOption", 'Z', 
			"If this is ticked, at any drift with warning window smaller than the treshold, the drift will be to a new blank classifier.");

	
	public FlagOption trainAfterDriftEvaluationOption = new FlagOption("trainAfterDriftEvaluation", 'B',
			"If enabled, it evaluates drifts as a predictive performance decrease (examples will not be fed to learner before drift detection).");

	public FlagOption testWithBKGOnWarnOption = new FlagOption("testWithBKGOnWarn", 'K',
			"If enabled, background learners will be used for testing rather than active ones during warnings (suitable for very sharp drifts).");
	
	public FlagOption insertOnEarlyDriftOption = new FlagOption("insertOnEarlyDrift", 'J',
			"If enabled, the active classifier will be inserted in case of early drift.");
	
	public FlagOption weightedTestsOnWarnOption = new FlagOption("weightedTestsOnWarn", 'L',
			"If enabled, both active and background learners will be tested (using a weighting mechanism).");
	
	public FloatOption betaOption = new FloatOption("beta", 'C', "Factor to punish mistakes by.", 0.5, 0.0, 1.0);

	public FlagOption trainActiveOnWarnOption = new FlagOption("trainActiveOnWarn", 'T',
			"If enabled, the active classifier is trained during warning too (this was enabled in the initial version of GroCH)");

	public FlagOption forceEarlyDriftsOption = new FlagOption("forceEarlyDrifts", 'F',
			"If enabled, it forces background drifts at early (sharpest) drifts (type 1 only: when the warning window is too small).");

	public FlagOption activeBetterWhenBkgNaNOption = new FlagOption("activeBetterWhenBkgNaN", 'U',
			"If enabled, when BKG error is NaN (e.g. warning window size 0) and Active has an error estimate (falling back to accumulated evaluator if window is empty), Active is considered better than BKG (True). By default (false), returns False so active tree is reset on drift.");

	
	//		"Stopping criteria as percentage (if 0, the static stopping criteria is )", 0, 0, 100.0);

	//		IntOption("minTopologySizeForDrift", 'k',"Minimum number of prototypes created before allowing a drift.", 1, 1, Integer.MAX_VALUE);
	//////////
	
	protected GroCHBaseLearner active;
	protected long instancesSeen;
	protected int subspaceSize;
	
	// Window statistics
	protected double lastError;

	// Warning and Drifts
	public long lastDriftOn;
	public long lastWarningOn;
	public long lastDriftDelta;

	// Drift and warning detection
	protected GroCHChangeDetector driftDetectionMethod;

	protected int numberOfDriftsDetected;
	protected int numberOfWarningsDetected;

	DriftEventLogger eventLogger;
	public int logLevel;

	Topology topology;
	Topology newTopology;
	Integer [] topologyAttributeSubset;
	Instances W;
	ConceptHistory CH;
	int conceptsSeen;
	int groupsSeen;
	boolean isOnWarningWindow;
	
	protected boolean debug_internalev = false;
	
	///////////////////////////////////////
	//
	// TRAINING AND TESTING OF THE ENSEMBLE
	// Data Management and Prediction modules are here.
	// All other modules also are orchestrated from here.
	// -----------------------------------
	
	private long cachedByteSize = -1L;
	private long lastByteSizeMeasuredAt = -1L;
	private boolean byteSizeDirty = true;

	@Override
	public long measureByteSize() {
		if (this.lastByteSizeMeasuredAt < 0 || this.byteSizeDirty || (this.instancesSeen - this.lastByteSizeMeasuredAt) >= 10000) {
			this.cachedByteSize = super.measureByteSize();
			this.lastByteSizeMeasuredAt = this.instancesSeen;
			this.byteSizeDirty = false;
		}
		return this.cachedByteSize;
	}

	@Override
	public void resetLearningImpl() {
		this.cachedByteSize = -1L;
		this.lastByteSizeMeasuredAt = -1L;
		this.byteSizeDirty = true;
		
		// Reset attributes
		this.active = null;
		this.subspaceSize = 0;
		this.instancesSeen = 0;
		this.topology = null;
		this.newTopology = null;
		this.conceptsSeen = 0;
		this.groupsSeen = 0;

		// Reset warning and drift detection related attributes
		this.lastDriftOn = 0;
		this.lastWarningOn = 0;
		this.lastDriftDelta = 0;

		this.numberOfDriftsDetected = 0;
		this.numberOfWarningsDetected = 0;

		// Init Drift Detector
		if (!this.disableDriftDetectionOption.isSet()) {
			this.driftDetectionMethod = new GroCHChangeDetector(this.driftDetectionMethodOption, 
					((ChangeDetector) getPreparedClassOption(this.driftDetectionMethodOption)).copy());
		}
		// Init Drift Detector for Warning detection.
		this.W = new Instances();  // list of training examples during warning window.
	}

	/**
	 * In GroCH, this method performs the actions of the classifier manager. Thus, in
	 * this method, warning and drift detection are performed. This method also send
	 * instances to the ensemble classifiers. Or to the single active classifier if
	 * ensemble size = 1 (default).
	 *
	 * New BKG classifiers and switching from and to CH may also need to be here.
	 *
	 * This also trains base classifiers, track warning and drifts, and orchestrate the comparisons and replacement of classifiers.
	 * Drifts and warnings are only accessible from here.
	 *
	 * 	Steps followed:
	 *  ----------------
	 * - 0 Initialization
	 * - 1 If the concept history is ready and it contains old classifiers, then test the training instance
	 * 		in each old classifier's internal evaluator to know how their errors compare against bkg one.
	 * - 2 Update error in active classifier.
	 * - 3 Update error in background classifier's internal evaluator.
	 * - 4 Train each base classifier, orchestrating drifts and switching of classifiers.
	 * - 5 Train base classifier (Lines 4-6 of algorithm)
	 * - 6 Check for drifts and warnings only if drift detection is enabled
	 * - 7.1 Check for warning only if the warning window is active.
	 * - 7.1.1 Otherwise update the topology (this is done as long as there is no active warnings).
	 * - Step 7.2 Update warning detection adding latest error
	 * - Step 7.2.0 Check if there was a change (warning signal). If so, start warning window;
	 * - Step 7.2.1 Update the warning detection object for the current object.
	 * 			  This effectively resets changes made to the object while it was still a bkglearner.
	 * - Step 7.2.2 Start warning window.
	 * - 7.3 Check for drift
	 * - 8: Log training event
	 *
	 * The method below implements the following lines of the algorithm:
	 * - Line 1: start topology
	 * - Lines 2-3: initialize ensemble (create base classifiers) and lists.
	 * The rest of the lines of the algorithm are triggered from here
	 * - Line 4-6: ClassifierTrain(c, x, y) -> // Train c on the current instance (x, y).
	 * - Lines 14-15 if warning detection is disabled, update this topology
	 * - Line 16-19: If a warning is detected, start warning window and clear buffer W.	 *
	 * - Lines 7-20: warningDetection:
	 * - Lines 22-33: driftDetection:
	 */
	@Override
	public void trainOnInstanceImpl(Instance instance) {
		++this.instancesSeen;
		
		
        if(this.active == null || (!this.disableDriftDetectionOption.isSet() && this.topology == null))
    		init(instance); // Step 0: Initialization
//                
		// Step 1: Update error in concept history learners
		if (!this.disableRecurringDriftDetectionOption.isSet() && this.CH != null
				&& this.CH.getWarnings().containsValue(true) && this.CH.size() > 0) {
			this.CH.updateHistoryErrors(instance);
		} // Steps 2-4: Iterate through the ensemble for following steps (active and bkg classifiers)
		updateEvaluators(instance);

		// Step 5: Train base classifier (Lines 4-6)
		if (!this.trainAfterDriftEvaluationOption.isSet()) {
			if (this.trainActiveOnWarnOption.isSet() || !this.isOnWarningWindow) {
				this.active.trainOnInstance(instance);
			}
		}
		
		// Step 6: Check for drifts and warnings only if drift detection is enabled
		if (!this.disableDriftDetectionOption.isSet()) {
			boolean correctlyClassified = Utils.maxIndex(this.active.getVotesForInstance(instance)) == (int) instance.classValue();
			if (this.isOnWarningWindow) { // If on warning, update weight of the bkg learner based on its result
				this.active.updateWeight(correctlyClassified, this.betaOption.getValue());
			    this.active.bkgLearner.updateWeight(Utils.maxIndex(this.active.bkgLearner.getVotesForInstance(instance)) == 
			    									(int) instance.classValue(), this.betaOption.getValue());
			}
			if (!this.trainAfterDriftEvaluationOption.isSet()) {
				if (this.isOnWarningWindow) trainDuringWarningImpl(instance); // Step 7.1: update actions on warning window
				else this.topology.trainOnInstanceImpl(instance); // Step 7.1.1: Lines 14-15: otherwise train topology
			}
			this.driftDetectionMethod.input(correctlyClassified ? 0.0 : 1.0);
			if (this.driftDetectionMethod.getWarning()) {
				if (this.driftDetectionMethod.hasNativeWarningZone() || !this.isOnWarningWindow) {
					initWarningWindow();
				}
			}
			if (this.driftDetectionMethod.getChange() | ((this.instancesSeen - this.lastDriftOn) % this.periodBetweenDriftsOption.getValue() == 0)) {
				long startTime = System.nanoTime();
				logConsole(1, "DRIFT DETECTED [Example " + this.instancesSeen + "]. Warning window size: " + this.W.size() + ", delta: " + (this.instancesSeen - this.lastDriftOn));
				this.lastDriftDelta = this.instancesSeen - this.lastDriftOn;
				logConsole(2, "Last drift was " + this.lastDriftDelta + " examples before.");
				logConsole(2, "DRIFT Delta equal or greater than insertion threshold? " + 
									(this.lastDriftDelta >= this.insertionPeriodOption.getValue()));
				driftHandlingImpl(correctlyClassified, instance);
				if (isEventLoggingEnabled() && this.logLevelOption.getValue() >= 1) {
					long endTime = System.nanoTime();
					logEvent(prepareDriftDurationEvent((endTime - startTime) / 1000000)); // in milliseconds.
				}
			}
		}
		
		// Step 5: Train base classifier after drift evaluation when -B is set
		if (this.trainAfterDriftEvaluationOption.isSet()) {
			if (this.trainActiveOnWarnOption.isSet()) this.active.trainOnInstance(instance);
			if (this.isOnWarningWindow) trainDuringWarningImpl(instance);
			else {
				if (!this.trainActiveOnWarnOption.isSet()) this.active.trainOnInstance(instance);
				this.topology.trainOnInstanceImpl(instance);
			}
		}
		
		// Step 8: Register training example in log
		if (isEventLoggingEnabled() && this.logLevelOption.getValue() >= 2)
			logEvent(getTrainExampleEvent());
	}

	public void updateEvaluators(Instance instance) {
//		DoubleVector pred = new DoubleVector(this.active.getVotesForInstance(instance));
		double[] pred = this.active.getVotesForInstance(instance);
		InstanceExample example = new InstanceExample(instance);
		this.active.evaluator.addResult(example, pred); //vote.getArrayRef()); // Step 2: Testing in active classifier

		if (!disableRecurringDriftDetectionOption.isSet()) { // Step 3: Update error in background classifier's
			if (this.active.bkgLearner != null && this.active.bkgLearner.internalWindowEvaluator != null
					&& this.active.bkgLearner.internalWindowEvaluator
							.containsIndex(this.active.bkgLearner.indexOriginal)) {
//				DoubleVector bkgVote = new DoubleVector(this.active.bkgLearner.getVotesForInstance(instance));
				double[] bkgPred = this.active.bkgLearner.getVotesForInstance(instance);
				
				// Update both active and bkg classifier internal evaluators
				this.active.bkgLearner.internalWindowEvaluator.addResult(example, bkgPred); // bkgVote.getArrayRef());
				this.active.internalWindowEvaluator.addResult(example, pred); // vote.getArrayRef());
			}
		}
	}
	

	@Override
	public double[] getVotesForInstance(Instance instance) {
		Instance testInstance = instance.copy();
		if (this.active == null) init(testInstance);
//		double[] pred = this.active.getVotesForInstance(testInstance);
		if (this.weightedTestsOnWarnOption.isSet()) {
			// If the bkg learner has more weight than the active learner, the prediction is performed with this.
			if (this.W.numInstances() >= this.minWSizeForDriftOption.getValue() &&
					this.active.bkgLearner.weight > this.active.weight) // only during the warning window
				return this.active.bkgLearner.getVotesForInstance(testInstance);
			else return this.active.getVotesForInstance(testInstance);
		}
		else {
			if (this.testWithBKGOnWarnOption.isSet()){
				if (this.W.numInstances() >= this.minWSizeForDriftOption.getValue()) {
					return this.active.bkgLearner.getVotesForInstance(testInstance);
				}
			} return this.active.getVotesForInstance(testInstance);
		}
	}

	@Override
	public boolean isRandomizable() {
		return true;
	}

	@Override
	public void getModelDescription(StringBuilder out, int indent) {
		int numGroups = (this.CH != null) ? this.CH.size() : 0;
		String activeName = (this.active != null && this.active.classifier != null)
				? this.active.classifier.getClass().getSimpleName()
				: "uninitialized";
		StringUtils.appendIndented(out, indent,
				"GroCH (active=" + activeName + ", conceptHistoryGroups=" + numGroups
				+ ", instancesSeen=" + this.instancesSeen + ")");
		StringUtils.appendNewline(out);
	}

	private static boolean hasConfiguredAttributeSubset(Integer[] subset) {
		return subset != null && subset.length > 0 && subset[0] != null && subset[0].intValue() != -1;
	}

	@Override
    protected Measurement[] getModelMeasurementsImpl() {
        List<Measurement> measurementList = new LinkedList<Measurement>();
        measurementList.add(new Measurement("Change detected", this.numberOfDriftsDetected));
        measurementList.add(new Measurement("Warning detected", this.numberOfWarningsDetected));
        this.numberOfDriftsDetected = 0;
        this.numberOfWarningsDetected = 0;
        return measurementList.toArray(new Measurement[measurementList.size()]);
    }
	
	private void init(Instance instance) {
		
		// If window resize policy -1 (always growing), then ...
		if (this.windowResizePolicyOption.getValue() == -1) {
			this.disableResizingOfAllWindowsOption.unset(); // GroCH does so for the CH classifiers as well
			this.minWindowSizeOption.setValue(1); // the minimum is == 1 (when the warning window starts)
			this.defaultWindowOption.setValue(1); // the default is == 1 (it starts at one when the warning window starts), and keeps growing.
		}
		// Only initialize the Concept History if recurring concepts are enabled
		if (!this.disableRecurringDriftDetectionOption.isSet() && this.CH == null) {
			this.topologyAttributeSubset = null;
			String rawSubset = this.topologyAttributeSubsetOption.getValue();
			if (rawSubset != null) {
				String trimmedSubset = rawSubset.trim();
				if (!trimmedSubset.isEmpty() && !"-1".equals(trimmedSubset) && !"-1,-1".equals(trimmedSubset)) {
					String[] featSubsetUnparsed = trimmedSubset.split(",");
					if (featSubsetUnparsed.length > 0 && !"-1".equals(featSubsetUnparsed[0].trim())) {
						this.topologyAttributeSubset = new Integer[featSubsetUnparsed.length];
						for (int i = 0; i < featSubsetUnparsed.length; i++) {
							this.topologyAttributeSubset[i] = Integer.valueOf(featSubsetUnparsed[i].trim());
						}
					}
				}
			}
			String[] pretrainSets = this.arffToInitCHOption.getValue().split(";");
			this.CH = new ConceptHistory(this.distThresholdOption.getValue(),
										 this.topologyAttributeSubset,
										 this.distanceMetricOption.getChosenLabel(),
										 this.numberOfMatricesOption.getChosenLabel(),
										 pretrainSets);
			if (disableTopologyLearnerOption.isSet()) this.topology = new Topology(this.topologyAttributeSubset, this.trainOnlineFlagOption.isSet());
			else {
				if (this.CH.computeSingleMatrix && this.CH.m_dist != null) this.topology = new Topology(this.topologyLearnerOption,
						this.topologyAttributeSubset, this.CH.m_dist, this.trainOnlineFlagOption.isSet());
				else this.topology = new Topology(this.topologyLearnerOption, this.topologyAttributeSubset, this.trainOnlineFlagOption.isSet());
			}
			this.topology.resetLearningImpl();
			if (this.initializeConceptHistoryOption.isSet()) initConceptHistory();
		}
		if (this.active == null) { // algorithm lines 2-3
			// Init the ensemble.
			BasicClassificationPerformanceEvaluator classificationEvaluator = (BasicClassificationPerformanceEvaluator)
			      getPreparedClassOption(this.evaluatorOption);

			this.W = (Instances) instance.copy().dataset();
			this.W.delete();
			this.isOnWarningWindow = false;

			this.eventLogger = new DriftEventLogger(
					this.eventsLogFileOption.getValue(), this.disableEventsLogFileOption.isSet());

			Classifier learner = (Classifier) getPreparedClassOption(this.baseLearnerOption);
			learner.resetLearning();

			this.active = new GroCHBaseLearner(0, // active classifier pos in an ensemble of active classifiers
					(Classifier) learner.copy(),
					(BasicClassificationPerformanceEvaluator) classificationEvaluator.copy(), this.instancesSeen,
					!this.disableDriftDetectionOption.isSet(), // these are still needed con the level below
					false, // is bkg?
					!this.disableRecurringDriftDetectionOption.isSet(),
					false, // first classifier is not in the CH.
					new Window(this.defaultWindowOption.getValue(),
							1, // size of increments/decrements
							this.minWindowSizeOption.getValue(),
							0.65, // "Decision threshold for recurring concepts (-1 = threshold option disabled)."
							false, // rememberConceptWindowOption?
							!this.disableResizingOfAllWindowsOption.isSet() ? true : false,
							this.windowResizePolicyOption.getValue()),
					null, // internalEvaluator window starts as NULL
					1, // first active learner is being used already once
					0); // no trained examples yet
		}
	}
	
	
	///////////////////////////////////////
	//
	// CLASSIFIER MANAGEMENT MODULE
	// Divided into three parts:
	// - Warning and drift handling (detection)
	// - Actions in case of drift
	// - Identification of new best group, classifier and trigger switch between classifiers.
	// -----------------------------------
	
	// WARNING AND DRIFT HANDLING

	/**
	 * Updates the background learner and warning buffer W while a warning window is active.
	 *
	 * @param inst incoming training instance
	 */
	protected void trainDuringWarningImpl(Instance inst) {
		// Step 1: Check if the warning window should be disabled (Lines 7-10)
		if (this.W.numInstances() > this.warningWindowSizeThresholdOption.getValue() || 
				// If the detector supports warning zones, drifts should be in the warning zone.
				(this.endOfWarningAfterWarningZoneOption.isSet() && 
				!this.driftDetectionMethod.isDualDetector() &&
				!this.driftDetectionMethod.getWarningZone())) 
			resetWarningWindow(true); // Line 8  // this is an addition when comparing to other state of the art classifiers under drift, as RCD and CPF
		else { 		 	
			// Step 2: Either warning window training/buffering or topology update (Lines 11-15)
			this.active.bkgLearner.classifier.trainOnInstance(inst); // Line 11
			this.W.add(inst.copy()); // Line 12
			
			// DEBUG
			if (this.debug_internalev) {
				logConsole(2, "------------------");
				logConsole(2, "W size: "+this.W.size());
				logConsole(2, "Internal window size: "+this.active.internalWindowEvaluator.getCurrentSize(0));
				logConsole(2, "BKG Internal window size: "+this.active.bkgLearner.internalWindowEvaluator.getCurrentSize(0));
				logConsole(2, "------------------");
			}
		}
	}
	
	/**
	 * The boolean refers to the start of a warning window
	 * */
	protected void resetWarningWindow(boolean startingWW){
		if (startingWW) {
			this.active.bkgLearner = null; // Lines 8 and 18
			this.active.internalWindowEvaluator = null;
			this.active.tmpCopyOfClassifier = null;
			logConsole(2, "[Example " + this.instancesSeen + "] BKG AND TMP CLASSIFIERS AND INTERNAL WINDOW RESTARTED");
			for (int i = 0; i < this.W.size(); i++) {
				Instance inst = this.W.get(i).copy();
				if (!this.trainActiveOnWarnOption.isSet()) this.active.classifier.trainOnInstance(inst);
				this.topology.trainOnInstanceImpl(inst);
			}
		}
		((GroCHChangeDetector) this.driftDetectionMethod).resetWarningDetector();
		this.W.delete(); // Lines 9 and 19 (it also initializes the object W)
		this.isOnWarningWindow = false;
		if (!startingWW) {
			logConsole(2, "WARNING WINDOW RESET [Example " + this.instancesSeen + "] (W deleted)");
		}
		if (!this.disableRecurringDriftDetectionOption.isSet()) this.CH.decreaseNumberOfWarnings(0); // update applicable concepts
	}
	
	/**
	 * This starts the warning window event
	 *
	 * The next steps are followed:
	 * - 0 Reset warning
	 * - 1 Update last error and make a backup of the current classifier in a concept object
	 * 		(the active one will be in use until the Drift is confirmed).
	 * - 2 Update of objects with warning.
	 * - 3 If the concept internal evaluator has been initialized for any other classifier on warning,
	 * 		add window size and last error of current classifier on warning.
	 *		Otherwise, initialize a new internal evaluator for the concept
	 * */
	protected void initWarningWindow() {
		this.lastWarningOn = this.instancesSeen;
		this.numberOfWarningsDetected++;
		logConsole(1, "WARNING DETECTED [Example " + this.instancesSeen + "]");
		
		// Step 0 (Lines 17-19)
		resetWarningWindow(true);

		// Step 1 Update last error and make a backup of the current classifier
		if (!this.disableRecurringDriftDetectionOption.isSet()) {
			this.active.saveCurrentConcept(this.instancesSeen); // line 18: Save a tmp copy of c as snapshot
		}
		// Step 2: Update of objects with warning.
		if (!this.disableRecurringDriftDetectionOption.isSet()) {
			this.active.createInternalEvaluator();
			this.CH.increaseNumberOfWarnings(0, this.active, this.lastError); // 0 is always the pos in an ensemble of only 1 active learner
		}
		if (isEventLoggingEnabled() && this.logLevelOption.getValue() >= 1) logEvent(getWarningEvent()); // Log this

		// Step 3: Create background Classifier
		this.active.createBkgClassifier(this.lastWarningOn); // line 19: create background classifier
		this.isOnWarningWindow = true;
		
		// Step 4: Reset weights to start even at the start of the warning window.
		this.active.resetWeight();
		this.active.bkgLearner.resetWeight();
	}

	protected void initConceptHistory() {
		String[] paths = this.arffToInitCHOption.getValue().split(";");
		if (paths.length > 0 && !paths[0].trim().isEmpty() && !"-1".equals(paths[0].trim())) {
			Instances [] datasets = new Instances[paths.length]; 
			for (int i = 0; i < datasets.length; i++) datasets[i] = loadDataset(paths[i]);
			
		    // for loop through 4 datasets
			for (int datasetID = 0; datasetID < datasets.length; datasetID++) {
				// 1 Create topology to GNG.
				Topology top = this.topology.clone(); // line 30  (new Topology does not create a new object due to the meta class for the clusterer)
				top.resetId();
				top.resetLearningImpl(); // line 30
				
				// 2 Create classifier
				Classifier c = (Classifier) getPreparedClassOption(this.baseLearnerOption);
				c.resetLearning();
				BasicClassificationPerformanceEvaluator classificationEvaluator = (BasicClassificationPerformanceEvaluator)
				      getPreparedClassOption(this.evaluatorOption);
				GroCHBaseLearner learner = new GroCHBaseLearner(0, // active classifier pos in an ensemble of active classifiers
						(Classifier) c.copy(),
						(BasicClassificationPerformanceEvaluator) classificationEvaluator.copy(), this.instancesSeen,
						!this.disableDriftDetectionOption.isSet(), // these are still needed con the level below
						false, // is bkg?
						!this.disableRecurringDriftDetectionOption.isSet(),
						false, // first classifier is not in the CH.
						new Window(this.defaultWindowOption.getValue(),
								1, // size of increments/decrements
								this.minWindowSizeOption.getValue(),
								0.65, // "Decision threshold for recurring concepts (-1 = threshold option disabled)."
								false, // rememberConceptWindowOption?
								!this.disableResizingOfAllWindowsOption.isSet() ? true : false,
								this.windowResizePolicyOption.getValue()),
						null, // internalEvaluator window starts as NULL
						0,
						0); // these learners pre-trained have never been used
				
				// 3 Instances to classifier and GNG
				int instancesSeen = 0;
				for (; instancesSeen < datasets[datasetID].numInstances(); instancesSeen++) {
					Instance inst = datasets[datasetID].get(instancesSeen);
					learner.trainOnInstance(inst);
					top.trainOnInstanceImpl(inst);
				}	
				if(!this.trainOnlineFlagOption.isSet()) top.trainFromBuffer();
				if(!this.insertExamplesOnlyOption.isSet()) learner.resetConceptBuffer();

				// 4 Add a new group to CH and a concept containing the classifier to that group
				int previousTopologyGroupId = this.groupsSeen++;
				Concept cn = new Concept(learner, 0, 0.5, instancesSeen);
				cn.setHistoryID(this.conceptsSeen++);				
				this.CH.createNewGroup(previousTopologyGroupId, top.clone(), this.topologyAttributeSubset); 
				this.CH.addLearnerToGroup(previousTopologyGroupId, cn);	
				
				// Debugging
				logConsole(2, "=========================");
				logConsole(2, "Creating group #"+datasetID+" with ID: "+previousTopologyGroupId+
						" Trained with "+instancesSeen+" instances from file "+paths[datasetID]);
				logConsole(2, "Its topology has "+(this.CH.get(previousTopologyGroupId).getTopologyPrototypes().numAttributes())+" prototypes.");
				logConsole(2, "It has now "+(this.CH.get(previousTopologyGroupId).values()).size()+" concepts");
			}	
			logMeanDistancesBetweenPretrainedGroups();
		}		
	}

	private void logMeanDistancesBetweenPretrainedGroups() {
		if (this.consoleLogLevelOption.getValue() < 2) {
			return;
		}
		logConsole(2, "Computing distance between groups");
		for (int i = 0; i < this.CH.size(); i++) {
			for (int j = 0; j < this.CH.size(); j++) {
				if (this.CH.distanceStrategy == null) {
					logConsole(2, "Please specify a distance metric for concept similarity.");
					continue;
				}
				Instances pi = this.CH.get(i).getTopologyPrototypes();
				Instances pj = this.CH.get(j).getTopologyPrototypes();
				double dist = this.CH.distanceStrategy.distance(pi, pj);
				logConsole(2, String.format("Mean %s distance between groups %d (size: %d) and %d (size: %d) is %.3f",
						this.CH.distanceMetric, i, pi.size(), j, pj.size(), dist));
			}
		}
	}

	protected Instances loadDataset(String pathToArff) {
		WekaToSamoaInstanceConverter conv = new WekaToSamoaInstanceConverter();
		try (BufferedReader reader = new BufferedReader(new FileReader(pathToArff))) {
			ArffReader arff = new ArffReader(reader);
			weka.core.Instances staticDataset = arff.getData();
			staticDataset.setClassIndex(staticDataset.numAttributes() - 1);
			return conv.samoaInstances(staticDataset);
		} catch (IOException e) {
			throw new IllegalArgumentException("Failed to load ARFF dataset from path: " + pathToArff, e);
		}
	}
	
	
	/**
	 * Class that defines the properties of the drift type when switching the active classifier
	 * */
	public class ConceptDrift implements Serializable {
		
		private static final long serialVersionUID = 1L;
		
		protected boolean falseAlarm;
		protected boolean bkgDrift;
		
		// Parameters regarding the retrieval
		protected boolean activeImprovesRetrieved;
		protected HashMap<Integer, Double> rankingOfRetGroupClassifiers;
		
		// Unused params
		protected int indexOfBestRecurringClassifier;
		protected int groupRetrieved;
		
		public ConceptDrift() {
			this.falseAlarm = false;
			this.activeImprovesRetrieved = false;
			this.rankingOfRetGroupClassifiers = null;
			this.indexOfBestRecurringClassifier = -1;
			this.groupRetrieved = -1;
			this.bkgDrift = false;
		}
		
		public ConceptDrift(boolean falseAlarm, boolean activeImprovesRetrieved, 
				HashMap<Integer, Double> rankingOfRetGroupClassifiers, 
				int indexOfBestRanked, int groupRetrieved, boolean bkgDrift){
			this.falseAlarm = falseAlarm;
			this.activeImprovesRetrieved = activeImprovesRetrieved;
			this.rankingOfRetGroupClassifiers = rankingOfRetGroupClassifiers;
			this.indexOfBestRecurringClassifier = indexOfBestRanked;
			this.groupRetrieved = groupRetrieved;
			this.bkgDrift = bkgDrift;
		}
		
		public boolean isFalseAlarm() {
			return this.falseAlarm;
		} 
		
		public boolean isBkgDrift() {
			return this.bkgDrift;
		}
		
		public boolean doesActiveImproveRecurring() {
			return this.activeImprovesRetrieved;
		}

		public int getRetrievedGroupID() {
			return this.groupRetrieved;
		}
		
		public void setFalseAlarm() {
			this.falseAlarm = true;
		}
	
	} 
	
	/**
	 * This method selects the next concept classifier and closest group topology when a drift is raised.
	 * 	Pselected is: a new P (Pn) in case of bkgDrift; Pc in case of false alarm; and Ph in case of recurring drift.
	 *
	 * The next steps are followed:
	 * - 0 Set false in case of drift at false as default.
	 *     Included for cases where driftDecisionMechanism > 0 and recurring drifts are enabled.
	 * - 1 Compare DT results using Window method and pick the best one between CH and bkg classifier.
	 *     It returns the best classifier in the object of the bkgLearner if there is not another base classifier
	 *      with lower error than active classifier (and driftDecisionMechanism > 0), then a false alarm is raised.
	 *     This step belong to line 29 in the algorithm: c = FindClassifier(c, b, GH) -> Assign best transition to next state.
	 * - 2 Orchestrate all the actions if the drift is confirmed and there is not a false alarm.
	 * - 4 Decrease amount of warnings in concept history and from evaluators
	 * - 3 reset base learner
	 *
	 * Lines of the algorithm Lines 22-25 are implemented here:
	 * -----------
	 * Insertion in CH (Lines 24-28)
	 * 	line 24: get prototypes from topology
	 * 	line 25: Group for storing old state
	 * 	line 26-27: create a new group represented by 'tmpPrototypes' from Tc
	 * Retrieval from CH and refresh (lines 28-32)
	 * 	line 28: push current classifier to Gc
	 * 	line 29: Update topology on Gc
	 * 	line 30: Group for retrieval of next state (selectDrift()) - In method switchActiveClassifier
	 * 	line 31: Add the examples during warning to a new topology.
	 * 	line 32: reset list W and warning flag
	 */
	protected void driftHandlingImpl(boolean correctlyClassified, Instance inst) {  // (remove second param sent if early drifts dont need to be forced)
		this.lastDriftOn = this.instancesSeen;
		this.numberOfDriftsDetected++;
		ArrayList<Integer> groupsRetrieved = new ArrayList<Integer>();
		ConceptDrift switchInfo = new ConceptDrift(); // Set false alarms (case 1) at false as default
		assert this.newTopology == null;  // it should start this as null

		// 1st Train Topology from buffer if the training is not online
		if (this.W.numInstances() >= this.minWSizeForDriftOption.getValue()) {
			logConsole(1, "DRIFT DETECTED [Example " + this.instancesSeen + "]. Current CH size: " + this.CH.size());
			
			// Retrieval from CH
			if (!this.disableRecurringDriftDetectionOption.isSet()) { // step 1: lines 29-31 of the algorithm
			    if (this.CH.hasGroups()) groupsRetrieved = this.CH.findGroups(this.W, false, this.multiClusterOption.isSet());
			    switchInfo = switchActiveClassifier(groupsRetrieved);
			    if (isEventLoggingEnabled() && this.logLevel >= 0) logEvent(getRetrievalFromCHEvent(switchInfo.getRetrievedGroupID()));  // this registers all retrievals (also in case of false alarms)
			} else if (isEventLoggingEnabled() && this.logLevelOption.getValue() >= 1) {
				if(this.multiPassTopologyTrainingOption.isSet()) this.topology.trainUntilFulfillingStoppingCriteria();
				if (isEventLoggingEnabled() && this.logLevel >= 0) logEvent(getBkgDriftEvent());
			}
			if (!switchInfo.isFalseAlarm()) insertionAndDrift(switchInfo, 
					true & 
					(this.active.instancesTrained > this.minInsertionThresholdOption.getValue()) & 
					(this.lastDriftDelta < this.insertionPeriodOption.getValue())); // Step 2
			
		} else {
			if (this.forceEarlyDriftsOption.isSet()) {
				logConsole(1, "EARLY_DRIFT_1 - NOT ENOUGH EXAMPLES DURING WARNING (" + this.W.size() + " in W)");
				if (this.W.numInstances() < 1 | this.alwaysResetWarningAtEarlyDriftOption.isSet()) {
					initWarningWindow();
					this.active.bkgLearner.classifier.trainOnInstance(inst);
				}
				groupsRetrieved.add(-1);
				switchInfo = switchActiveClassifier(groupsRetrieved);
				if (!switchInfo.isFalseAlarm()) {
					insertionAndDrift(switchInfo, insertOnEarlyDriftOption.isSet());
				}
			} else if (!this.driftDetectionMethod.hasNativeWarningZone()) {
				logConsole(1, "DRIFT TO BKG MODEL (Early drift on warning-less detector)");
				if (!this.isOnWarningWindow || this.active.bkgLearner == null) {
					initWarningWindow();
					if (!this.trainAfterDriftEvaluationOption.isSet()) {
						this.active.bkgLearner.classifier.trainOnInstance(inst);
					}
				} else if (this.W.numInstances() == 0 && !this.trainAfterDriftEvaluationOption.isSet()) {
					this.active.bkgLearner.classifier.trainOnInstance(inst);
				}
				registerBkgDrift();
				switchInfo = new ConceptDrift(false, false, new HashMap<Integer, Double>(), -1, -1, true);
				insertionAndDrift(switchInfo, this.insertOnEarlyDriftOption.isSet());
			} else {
				if (this.W.numInstances() < this.minWSizeForDriftOption.getValue()) {
					logConsole(1, "EARLY_DRIFT_1 - NOT ENOUGH EXAMPLES DURING WARNING (" + this.W.size() + " in W)");
				}
				registerDriftFalseAlarm();
				switchInfo.setFalseAlarm();
			}
		}
		if (switchInfo.isFalseAlarm() && this.saveClassifiersOnFalseAlarmOption.isSet() && this.active.tmpCopyOfClassifier != null) {
			logConsole(1, "FALSE ALARM ON DRIFT SIGNAL - RETAINING WARNING WINDOW");
			insertConceptToCH(switchInfo);
		}
		logConsole(2, "Pn size: " + this.topology.getNumberOfPrototypesCreated());
		this.driftDetectionMethod.resetAfterDrift(
				((ChangeDetector) getPreparedClassOption(this.driftDetectionMethodOption)).copy());

		this.newTopology = null;
		logConsole(2, "Old topology size: " + this.topology.getPrototypes().size());
	}

	protected void insertionAndDrift(ConceptDrift switchInfo, boolean insert) {
		this.byteSizeDirty = true;
		if (insert) insertConceptToCH(switchInfo);  // Insertion in CH (Lines 23-26) 
		this.active.reset(); // reset base classifier and transition to bkg or recurring learner (step 3)
		
		logConsole(2, "OLD TOPOLOGY USED FOR INSERTION. NOW 'TRANSFER' OF EXAMPLES RECEIVED DURING WARNING.");
		// Reset warning related params (but not the learners as these are used at the next step)
		if (this.newTopology != null) this.topology = updateTopology(this.newTopology.clone(), this.W); // line 31
		assert this.newTopology != null;
		if (!this.trainOnlineFlagOption.isSet()) this.topology.trainFromBuffer();
		logConsole(2, "W HAS " + this.W.size() + " INSTANCES.");
		logConsole(2, "Topology after drift has a size of: " + this.topology.getPrototypes().size());
		logConsole(2, "Topology after drift has seen: " + this.topology.getInstancesSeenByLearner() + " examples.");
		logConsole(2, "Base classifier after drift has seen: " + this.active.instancesTrained + " examples");
		resetWarningWindow(false); // step 4 and line 32. false as argument as the bkg related params are reseted in the prior line.
	}

	/**
	 * Inserts the pre-warning active classifier snapshot into the Concept History
	 * when the topology meets the minimum prototype count and replacement conditions.
	 *
	 * @param retrievalProperties outcome of the Concept History retrieval and drift decision
	 */
	protected void insertConceptToCH(ConceptDrift retrievalProperties) {
		
		// Update topology for the insertion if the training of it it's done in batches when a drift is detected
		logConsole(2, "Training from buffer? " + !this.trainOnlineFlagOption.isSet());
		if (!this.trainOnlineFlagOption.isSet()) this.topology.trainFromBuffer();
		
		logConsole(2, "Pc size: " + this.topology.getNumberOfPrototypesCreated());
		
		// Insertion in CH (Lines 23-26)
		if (this.topology.getNumberOfPrototypesCreated() >= this.minTopologySizeForDriftOption.getValue()){
			logConsole(2, "The topology has been trained (before the warning) with " + this.topology.getInstancesSeenByLearner() + " instances so far.");
			logConsole(2, "This is beyond the treshold so GroCH proceeds to insert to the CH.");
			
			// First, it needs to find the group ID for the insertion
			Instances tmpPrototypes = this.topology.getPrototypes(); // line 23
			int groupRetrieved = retrievalProperties.getRetrievedGroupID();
			boolean activeImprovesBestRetrieved = retrievalProperties.doesActiveImproveRecurring();
			int groupInserted = this.CH.findGroups(tmpPrototypes, true, false).get(0); // line 24
			if (isEventLoggingEnabled() && this.logLevel >= 0) logEvent(getInsertionToCHEvent(groupInserted));
			if (this.CH.size() == 0 || groupInserted == -1) { // line 25
				groupInserted = this.groupsSeen++;
				logConsole(1, "Creating NEW Group " + groupInserted + " in CH");
				this.CH.createNewGroup(groupInserted, this.topology.clone(), this.topologyAttributeSubset); //, this.newTopology); // line 27
			} else {
				logConsole(1, "Matched Existing Group " + groupInserted + " in CH for GC");
			}
						
			// Move copy of active classifier made before warning to Concept History.
			this.active.tmpCopyOfClassifier.setHistoryID(this.conceptsSeen++);

			// Only insert if the group differs or active improves retrieved
			if (groupRetrieved != groupInserted || activeImprovesBestRetrieved ||
					this.alwaysInsertClassifiersOption.isSet()) {
				logConsole(2, "GROUP SIZE IS: " + this.CH.getConceptsFromGroup(groupInserted).size());
				if (this.CH.getConceptsFromGroup(groupInserted).size() >= maxGroupSizeOption.getValue()){
					logConsole(1, "GROUP MAX SIZE EXCEEDED in Group " + groupInserted + " (Size: " + this.CH.getConceptsFromGroup(groupInserted).size() + ")");
					ArrayList<Integer> beforeKeys = new ArrayList<>(this.CH.getConceptKeySetFromGroup(groupInserted));
					Integer evictedKey = -1;
					// Then remove a classifier using a policy
					switch (this.groupReplacementPolicyOption.getChosenLabel()) {
						case "Least Used Model":  
							ArrayList<Integer> subset = getMinKeys(this.CH.getConceptTimesUsedFromGroup(groupInserted)); // least used classifiers
							evictedKey = getMinKey(this.CH.getConceptLastTimeUsedFromGroupSubset(groupInserted, subset));
							break;
						case "FIFO":
							evictedKey = getMinKey(this.CH.getConceptLastTimeUsedFromGroup(groupInserted));
							break;
						default:
							break;
					}
					if (evictedKey != -1) {
						Concept evictedConcept = this.CH.get(groupInserted).getConcept(evictedKey);
						long cAt = evictedConcept != null ? evictedConcept.getCreatedOn() : -1;
						long ltu = evictedConcept != null ? evictedConcept.instancesSeen : -1;
						long usage = evictedConcept != null ? evictedConcept.getTimesUsed() : -1;
						Classifier evictedClassifier = evictedConcept != null && evictedConcept.ConceptLearner != null ? evictedConcept.ConceptLearner.classifier : null;

						this.CH.removeLearnerFromGroup(groupInserted, evictedKey);
						ArrayList<Integer> afterKeys = new ArrayList<>(this.CH.getConceptKeySetFromGroup(groupInserted));

						logConsole(1, "RemoveClassifier in Group " + groupInserted + " (Policy='" + this.groupReplacementPolicyOption.getChosenLabel() + "'): evicted id=" + evictedKey + " (c_at=" + cAt + ", ltu=" + ltu + ", usage=" + usage + "). Size: " + beforeKeys.size() + " -> " + afterKeys.size());
						logConsole(2, "    Before removal: " + beforeKeys);
						logConsole(2, "    After removal:  " + afterKeys);
						if (this.consoleLogLevelOption.getValue() >= 3) {
							logConsole(3, "    Evicted model structure: " + describeLearner(evictedClassifier));
							for (int remKey : afterKeys) {
								Concept remC = this.CH.get(groupInserted).getConcept(remKey);
								Classifier remClf = remC != null && remC.ConceptLearner != null ? remC.ConceptLearner.classifier : null;
								logConsole(3, "    Remaining model #" + remKey + ": " + describeLearner(remClf));
							}
						}
					}
				}			
				// If we insert only examples to a single classifier per group, then only create a classifier if it's the first one in the group
				if (!this.insertExamplesOnlyOption.isSet() | this.CH.getConceptsFromGroup(groupInserted).size() == 0) {
					int newConceptId = this.active.tmpCopyOfClassifier.historyIndex;
					this.CH.addLearnerToGroup(groupInserted, this.active.tmpCopyOfClassifier); // line 28
					logConsole(1, "INSERTING FOREGROUND MODEL (id=" + newConceptId + ") into Group " + groupInserted + " (size after: " + this.CH.getConceptsFromGroup(groupInserted).size() + ")");
					logConsole(2, "  Group " + groupInserted + " classifiers: " + this.CH.getConceptKeySetFromGroup(groupInserted));
					if (this.consoleLogLevelOption.getValue() >= 3) {
						Classifier insertedClf = this.active.tmpCopyOfClassifier.ConceptLearner != null ? this.active.tmpCopyOfClassifier.ConceptLearner.classifier : null;
						logConsole(3, "  Inserted classifier tree structure: " + describeLearner(insertedClf));
					}
				} else if (this.insertExamplesOnlyOption.isSet()) {
					assert this.active.instancesTrained == (long) this.active.conceptBuffer.size();
					logConsole(2, "Concept buffer size before training: " + this.active.conceptBuffer.size());
					this.CH.trainGroupLearner(groupInserted, this.CH.get(groupInserted).keys().get(0), this.active.conceptBuffer);
					logConsole(2, "Concept buffer size after training: " + this.active.conceptBuffer.size());
				}
			} else {
				logConsole(1, "SKIPPING INSERTION: Error is not lower than best in identical group");
			}
			
			if (this.updateGroupTopologiesOption.isSet()) {
				this.CH.setGroupTopology(groupInserted, this.topology.clone());
			}
			
		} else {		
			// Logging each independent case. First lack of prototypes for drift and after, missing examples 
			//  in the warning window and trigger relevant actions according to option values.
			if (this.topology.getNumberOfPrototypesCreated() < this.minTopologySizeForDriftOption.getValue())
				logConsole(1, "There weren't enough prototypes in the topology.");
		}
	}

	
	// DRIFT ACTIONS

	/**
	 * Registers a drift false alarm; both the active classifier and the active topology remain unchanged.
	 */
	protected boolean registerDriftFalseAlarm() {
		if (isEventLoggingEnabled() && this.logLevel >= 0) logEvent(getFalseAlarmEvent());
		return true;
	}

	/**
	 * Registers a recurring drift by copying the best historical learner and topology from the matched group.
	 */
	protected void registerRecurringDrift(Integer indexOfBestRanked, int historyGroup) {
		if (isEventLoggingEnabled() && this.logLevel >= 0)
			logEvent(getRecurringDriftEvent(indexOfBestRanked, historyGroup));
		this.active.bkgLearner = this.CH.copyConcept(historyGroup, indexOfBestRanked);
		for (int i = 0; i < this.W.size(); i++) {
			this.active.bkgLearner.classifier.trainOnInstance(this.W.get(i));
		}
		this.newTopology = this.CH.copyTopologyFromGroup(historyGroup);  // then Pn = Ph  (line 30)
		this.newTopology.resetId();
	}

	/**
	 * Registers a background drift and initializes a fresh topology for the incoming concept.
	 */
	protected void registerBkgDrift() {
		if (isEventLoggingEnabled() && this.logLevel >= 0) logEvent(getBkgDriftEvent());
		this.newTopology = this.topology.clone(); // line 30  (new Topology does not create a new object due to the meta class for the clusterer)
		this.newTopology.resetId();
		this.newTopology.resetLearningImpl(); // line 30
	}

	// IDENTIFICATION OF NEXT STATE

	/**
	 * This method ranks all applicable base classifiers in the Concept History (CH)
	 * It also selects the next classifier to be active, or it raises a false alarm
	 * if the drift should be reconsidered.
	 *
	 * It implements the line 30 of the algorithm.
	 *  get topology of the group (methods 'registerDrift...') and retrieve the best classifier
	 *
	 * -----------------------------------------------------------------------------------------------------------------
	 * False alarms depend on the drift decision mechanism
	 * -----------------------------------------------------------------------------------------------------------------
	 *
	 * False alarms are taken into consideration for drifts (the warning will be still active
	 * even if a false alarm is raised for a drift in the same active classifier).
	 * If the background learner is NULL, we consider that the drift signal may have been caused
	 * by a too sensitive drift detection parameterization. In this case, it's clearly
	 * too soon to change the active classifier. Therefore we raise a drift signal.
	 *
	 * We also raise a false alarm when the active classifier obtains less error than the
	 * bkg classifier and all of the classifiers from the CH.
	 *
	 * -----------------------------------------------------------------------------------------------------------------
	 * If the active classifier is not the best available choice / false alarm is
	 * raised, the following logic applies:
	 * -----------------------------------------------------------------------------------------------------------------
	 * If bkgBetterThanCHbaseClassifier == False, the minimum error of the base
	 * classifiers in the CH is not lower than the error of the bkg classifier.
	 * Then, register background drift.
	 *
	 * If CHranking.size() == 0, no applicable concepts for the active classifier in
	 * the concept history. Then, we register background drift. Otherwise, a
	 * recurring drift is the best option.
	 *
	 * @param historyGroups candidate Concept History group IDs matching the warning window
	 * @return drift decision summary
	 */
	protected ConceptDrift switchActiveClassifier(ArrayList<Integer> historyGroups) {
	    int indexOfBestRanked = -1;
		double errorOfBestRanked = -1.0;
		boolean activeImprovesRecurring = false;
		boolean isBkgDrift = false;
		HashMap<Integer, Double> ranking = new HashMap<Integer, Double> ();
		
		// 1 Raise a false alarm for the drift if the background learner is not ready
		if (this.active.bkgLearner == null) {
			logConsole(1, "SelectDrift: FALSE ALARM (lack of BKG classifier on " + this.lastDriftOn + ")");
			return new ConceptDrift(registerDriftFalseAlarm(), false, ranking, indexOfBestRanked, historyGroups.get(0), false);  // first pos is the closest group (we don't compare rankings here)
		}
		// 2 Retrieve best applicable classifier from Concept History (if a CH group applies)
		int historyGroup;
		if (historyGroups.size() > 0 && historyGroups.get(0) != -1) {
			GroupRank bestGroup = rankConceptHistoryClassifiers(historyGroups);
			historyGroup = bestGroup.getGroup();
			ranking = bestGroup.getRank();
		} else historyGroup = -1;
		if (ranking.size() > 0) {
			ArrayList<Integer> indexesOfBestRanked = getMinKeys(ranking); // find indexes of concepts with lowest values (error)
			logConsole(2, "SelectDrift candidates ranking: " + ranking.toString() + " (Priority: " + this.priorityOfRecurringClassifiersOption.getChosenLabel() + ")");
			if (this.priorityOfRecurringClassifiersOption.getChosenLabel().equals("Old")) {
				indexOfBestRanked = getMinKey(this.CH.getConceptLastTimeUsedFromGroupSubset(historyGroup, indexesOfBestRanked));
			} else {  // Prioritise the last ones used
				indexOfBestRanked = getMaxKey(this.CH.getConceptLastTimeUsedFromGroupSubset(historyGroup, indexesOfBestRanked));
			}
			errorOfBestRanked = Collections.min(ranking.values());
			activeImprovesRecurring = activeIsBetterThanCHbaseClassifier(errorOfBestRanked);
			logConsole(2, "  err_c=" + String.format("%.4f", this.active.lastError) + ", best_recurring_err=" + String.format("%.4f", errorOfBestRanked) + ", best_idx=" + indexOfBestRanked);
		}
		// 3 Compare this against the background classifier and make the decision.
		if (activeIsBetterThanBKGbaseClassifier()) {
			if (ranking.size() > 0 && !activeImprovesRecurring) {
				if(this.multiPassTopologyTrainingOption.isSet()) this.topology.trainUntilFulfillingStoppingCriteria();
				registerRecurringDrift(indexOfBestRanked, historyGroup);
				logConsole(1, "SelectDrift: TRANSITION TO HISTORICAL MODEL (selected id=" + indexOfBestRanked + " from group " + historyGroup + ", err=" + String.format("%.4f", errorOfBestRanked) + ")");
				if (this.consoleLogLevelOption.getValue() >= 3) {
					logConsole(3, "  Retrieved model tree structure: " + describeLearner(this.active.bkgLearner != null ? this.active.bkgLearner.classifier : null));
				}
			}
			// False alarm if active classifier is still the best one and when there are no applicable concepts.
			else {
				logConsole(1, "SelectDrift: FALSE ALARM - Retaining Foreground (err_c=" + String.format("%.4f", this.active.lastError) + " <= err_b=" + String.format("%.4f", this.active.bkgLearner != null ? this.active.bkgLearner.lastError : 0.0) + ")");
				return new ConceptDrift(registerDriftFalseAlarm(), true, // true as active improves the retrieved
						ranking, indexOfBestRanked, historyGroup, false); 
			}
		} else {
			if(this.multiPassTopologyTrainingOption.isSet()) this.topology.trainUntilFulfillingStoppingCriteria();
			if (ranking.size() > 0 && CHbaseClassifierIsBetterThanBkg(errorOfBestRanked)) {
				registerRecurringDrift(indexOfBestRanked, historyGroup);
				logConsole(1, "SelectDrift: TRANSITION TO HISTORICAL MODEL (selected id=" + indexOfBestRanked + " from group " + historyGroup + ", err=" + String.format("%.4f", errorOfBestRanked) + ")");
				if (this.consoleLogLevelOption.getValue() >= 3) {
					logConsole(3, "  Retrieved model tree structure: " + describeLearner(this.active.bkgLearner != null ? this.active.bkgLearner.classifier : null));
				}
			} else {
				registerBkgDrift();
				isBkgDrift = true;
				logConsole(1, "SelectDrift: TRANSITION TO BACKGROUND MODEL");
				if (this.consoleLogLevelOption.getValue() >= 3) {
					logConsole(3, "  Background model tree structure: " + describeLearner(this.active.bkgLearner != null ? this.active.bkgLearner.classifier : null));
				}
			}
		} 
		return new ConceptDrift(false, activeImprovesRecurring, ranking, indexOfBestRanked, historyGroup, isBkgDrift); // No false alarms raised at this point
	}

	/**
	 * This auxiliary function updates either old or new topologies that will be merged with, compared with, or will replace to the current one.
	 * */
	protected Topology updateTopology(Topology top, Instances w2) {
		for (int instPos = 0; instPos < w2.numInstances(); instPos++) {
			top.trainOnInstanceImpl(w2.get(instPos).copy());
		}
		return top;
	}
		
    /**
     * This function ranks the best concepts from a given group of the Concept History
     */
	protected HashMap<Integer, Double> rankConceptHistoryClassifiers(int historyGroup) {
		HashMap<Integer, Double> groupRanking = new HashMap<Integer, Double>();
		for (Concept auxConcept : this.CH.getConceptsFromGroup(historyGroup))
			if (auxConcept.ConceptLearner.internalWindowEvaluator != null
					&& auxConcept.ConceptLearner.internalWindowEvaluator.containsIndex(0)) { // 0 is the pos of the active learner in an ensemble
				groupRanking.put(auxConcept.getHistoryIndex(),
						((DynamicWindowClassificationPerformanceEvaluator) auxConcept.ConceptLearner.internalWindowEvaluator)
								.getFractionIncorrectlyClassified(0));
			}
		logConsole(2, "  Group " + historyGroup + " ranking: " + groupRanking.toString());
		return groupRanking;
	}
	
	
	protected GroupRank rankConceptHistoryClassifiers(ArrayList<Integer> relevantGroups) {
		
		double minErr = 100.0;
		int bestGroup = -1;
		HashMap<Integer, Double> bestGroupRanking = new HashMap<Integer, Double>();

		for (int i = 0; i < relevantGroups.size(); i++) {
			int historyGroup = relevantGroups.get(i);
			
			HashMap<Integer, Double> groupRanking = new HashMap<Integer, Double>();
			for (Concept auxConcept : this.CH.getConceptsFromGroup(historyGroup)) {
				if (auxConcept.ConceptLearner.internalWindowEvaluator != null
						&& auxConcept.ConceptLearner.internalWindowEvaluator.containsIndex(0)) { // 0 is the pos of the active learner in an ensemble
					double result = ((DynamicWindowClassificationPerformanceEvaluator) 
							auxConcept.ConceptLearner.internalWindowEvaluator).getFractionIncorrectlyClassified(0);
					groupRanking.put(auxConcept.getHistoryIndex(), result);
					logConsole(2, "  Candidate from group " + historyGroup + " (id=" + auxConcept.getHistoryIndex() + ") has err=" + String.format("%.4f", result));

					if (result < minErr) {
						logConsole(2, "  Candidate from group " + historyGroup + " improves min with err=" + String.format("%.4f", result));
						minErr = result;
						bestGroup = historyGroup;
						bestGroupRanking = groupRanking;
					}
				}
			}
		}
		if (bestGroup == -1 && !relevantGroups.isEmpty()) {
			bestGroup = relevantGroups.get(0);
		}
		logConsole(2, "The best group is: " + bestGroup + " with ranking: " + bestGroupRanking.toString());
		return new GroupRank(bestGroup, bestGroupRanking);
	}
	
	final class GroupRank implements Serializable {
	    private static final long serialVersionUID = 1L;
	    private final int group;
	    private final HashMap<Integer, Double> rank;

	    public GroupRank(int group, HashMap<Integer, Double> rank) {
	        this.group = group;
	        this.rank = rank;
	    }

	    public int getGroup() {
	        return group;
	    }

	    public HashMap<Integer, Double> getRank() {
	        return rank;
	    }
	}


	/**
	 * Aux method for getting the best classifier (used to rank classifiers from a group in the CH)
	 * */
	protected Integer getMinKey(Map<Integer, Double> map) {
		Integer minKey = null;
		double minValue = Double.MAX_VALUE;
		for (Integer key : map.keySet()) {
			double value = map.get(key);
			if (value < minValue) {
				minValue = value;
				minKey = key;
			}
		} return minKey;
	}
	
	/**
	 * Aux method for getting a list of the classifiers with the min value of something
	 * */
	protected ArrayList<Integer> getMinKeys(Map<Integer, Double> map) {
		ArrayList<Integer> minKeys = new ArrayList<Integer>();
		double minValue = Double.MAX_VALUE;
		for (Integer key : map.keySet()) {
			double value = map.get(key);
			if (value < minValue) {
				minValue = value;
				minKeys = new ArrayList<Integer>();
				minKeys.add(key);
			} else if (value == minValue) {
				minKeys.add(key);
			}
		} return minKeys;
	}
	
	
	/**
	 * Aux method for getting the worst classifier (used to remove classifiers from a group in the CH)
	 * */
	protected Integer getMaxKey(Map<Integer, Double> map) {
		Integer maxKey = null;
		double maxValue = -Double.MAX_VALUE;
		for (Integer key : map.keySet()) {
			double value = map.get(key);
			if (value > maxValue) {
				maxValue = value;
				maxKey = key;
			}
		} return maxKey;
	}

	protected boolean activeIsBetterThanBKGbaseClassifier() {
		double activeErr = ((DynamicWindowClassificationPerformanceEvaluator) this.active.internalWindowEvaluator)
			.getFractionIncorrectlyClassified(this.active.indexOriginal);
		double bkgErr = ((DynamicWindowClassificationPerformanceEvaluator)
			this.active.bkgLearner.internalWindowEvaluator).getFractionIncorrectlyClassified(this.active.bkgLearner.indexOriginal);
		boolean activeBetter;
		if (this.activeBetterWhenBkgNaNOption.isSet()) {
			if (Double.isNaN(activeErr)) {
				activeErr = this.active.evaluator.getFractionIncorrectlyClassified();
			}
			activeBetter = !Double.isNaN(activeErr) && (Double.isNaN(bkgErr) || activeErr <= bkgErr);
		} else {
			activeBetter = (activeErr <= bkgErr);
		}
		// DEBUG
		logConsole(2, "[Example " + this.instancesSeen + "] Comparison of classifiers -  WW size: " + this.W.size());
		logConsole(2, "ACTIVE: " + activeErr);
		logConsole(2, "BKG: " + bkgErr);
		logConsole(2, "activeBetterThanBKGbaseClassifier: " + activeBetter);
		
		return activeBetter;
	}

	protected boolean activeIsBetterThanCHbaseClassifier(double bestFromCH) {
		//DEBUG
		logConsole(2, "Comparison on instance: "+this.instancesSeen);
		logConsole(2, "ACTIVE: "+((DynamicWindowClassificationPerformanceEvaluator) this.active.internalWindowEvaluator)
				.getFractionIncorrectlyClassified(this.active.indexOriginal));
		logConsole(2, "CH: "+bestFromCH);
		logConsole(2, "activeBetterThanCHbaseClassifier: "+(((DynamicWindowClassificationPerformanceEvaluator) this.active.internalWindowEvaluator)
					.getFractionIncorrectlyClassified(this.active.indexOriginal) <= bestFromCH));
		if(((DynamicWindowClassificationPerformanceEvaluator) this.active.internalWindowEvaluator)
				.getFractionIncorrectlyClassified(this.active.indexOriginal) == bestFromCH){
			logConsole(2, "IMPORTANT: ACTIVE CLASSIFIER ERR == BEST FROM CH");
		}

		return (((DynamicWindowClassificationPerformanceEvaluator) this.active.internalWindowEvaluator)
			.getFractionIncorrectlyClassified(this.active.indexOriginal) <= bestFromCH);
	}

	protected boolean CHbaseClassifierIsBetterThanBkg(double bestFromCH) {
		// DEBUG
		logConsole(2, "Comparison on instance: "+this.instancesSeen);
		logConsole(2, "BKG: "+((DynamicWindowClassificationPerformanceEvaluator) this.active.bkgLearner.internalWindowEvaluator)
				.getFractionIncorrectlyClassified(this.active.bkgLearner.indexOriginal));
		logConsole(2, "CH: "+bestFromCH);
		logConsole(2, "bkgBetterThanCHbaseClassifier: "+(bestFromCH <= ((DynamicWindowClassificationPerformanceEvaluator) this.active.bkgLearner.internalWindowEvaluator)
				.getFractionIncorrectlyClassified(this.active.bkgLearner.indexOriginal)));
		
		if (bestFromCH == ((DynamicWindowClassificationPerformanceEvaluator) this.active.bkgLearner.internalWindowEvaluator)
				.getFractionIncorrectlyClassified(this.active.bkgLearner.indexOriginal)) {
			logConsole(2, "IMPORTANT: BKG CLASSIFIER ERR == BEST FROM CH");
		}
		
		return (bestFromCH <= ((DynamicWindowClassificationPerformanceEvaluator) this.active.bkgLearner.internalWindowEvaluator)
				.getFractionIncorrectlyClassified(this.active.bkgLearner.indexOriginal));
	}
	
	///////////////////////////////////////
	//
	// LOGGING FUNCTIONS
	// -----------------------------------

	public String[] getTrainExampleEvent() {
		String[] eventLog = { String.valueOf(instancesSeen), "Train example", String.valueOf(0),
				String.valueOf(this.active.evaluator.getPerformanceMeasurements()[1].getValue()),
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""), // warning one
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""),
				String.valueOf(this.instancesSeen), String.valueOf(this.active.evaluator.getFractionIncorrectlyClassified()),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings().size(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getNumberOfActiveWarnings(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings(): "N/A"),
				"N/A", 
				"N/A", 
				"N/A",
				"N/A",
				"N/A",
				"N/A"};
		return eventLog;
	}
	
	public String[] prepareDriftDurationEvent(long duration) {
		logConsole(2, "Duration of Drift in milliseconds: " + duration);

		String[] eventLog = { String.valueOf(instancesSeen), "Change of duration --- " +duration , String.valueOf(0),
				String.valueOf(this.active.evaluator.getPerformanceMeasurements()[1].getValue()),
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""), // warning one
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""),
				String.valueOf(this.instancesSeen), String.valueOf(this.active.evaluator.getFractionIncorrectlyClassified()),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings().size(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getNumberOfActiveWarnings(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings(): "N/A"),
				"N/A", 
				"N/A", 
				"N/A",
				"N/A",
				"N/A",
				"N/A"};
		return eventLog;
	}

	public String[] getWarningEvent() {

		logConsole(2, "WARNING ON IN MODEL #0. CH: " + CH.classifiersKeySet().toString());

		String[] warningLog = { String.valueOf(this.lastWarningOn), "WARNING-START", // event
				String.valueOf(0),
				String.valueOf(this.active.evaluator.getPerformanceMeasurements()[1].getValue()),
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""), // warning one
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""),
				String.valueOf(this.instancesSeen), String.valueOf(this.active.evaluator.getFractionIncorrectlyClassified()),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings().size(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getNumberOfActiveWarnings(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings(): "N/A"),
				(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.classifiersKeySet().toString(): "N/A"),
				"N/A", 
				"N/A",
				"N/A",
				"N/A",
				"N/A"};
		// 1279,1,WARNING-START,0.74,{F,T,F;F;F;F},...

		return warningLog;
	}

	public String[] getBkgDriftEvent() {
		logConsole(1, "DRIFT RESET TO NEW BKG MODEL #" + this.active.bkgLearner.indexOriginal);
		String[] eventLog = {
				String.valueOf(this.lastDriftOn), "DRIFT TO BKG MODEL", String.valueOf(0),
				String.valueOf(this.active.evaluator.getPerformanceMeasurements()[1].getValue()),
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""), // warning one
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""),
				String.valueOf(this.instancesSeen), String.valueOf(this.active.evaluator.getFractionIncorrectlyClassified()),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings().size(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getNumberOfActiveWarnings(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings(): "N/A"),
				"N/A", 
				"N/A", 
				"N/A",
				String.valueOf(this.topology.getExplicitlyFlushedInstancesSeen()),
				String.valueOf(this.topology.getExplicitlyFlushedPrototypesCreated()),
				"DISABLED DUE TO COMPUTATIONAL COST"};
		return eventLog;
	}
	
	
	public String[] getInsertionToCHEvent(int groupId) {
		logConsole(1, "INSERTION OF CLASSIFIER TO GROUP {" + groupId + "} of CH.");
		
		String[] eventLog = {
				String.valueOf(this.lastDriftOn), "INSERTION TO GROUP {"+groupId+"}", String.valueOf(0),
				String.valueOf(this.active.evaluator.getPerformanceMeasurements()[1].getValue()),
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""), // warning one
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""),
				String.valueOf(this.instancesSeen), String.valueOf(this.active.evaluator.getFractionIncorrectlyClassified()),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings().size(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getNumberOfActiveWarnings(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings(): "N/A"),
				(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.classifiersKeySet().toString(): "N/A"),
				"N/A", 
				"N/A",
				"N/A",
				"N/A",
				"N/A"};
		return eventLog;
	}
	
	
	public String[] getRetrievalFromCHEvent(int groupId) {
		logConsole(1, "RETRIEVAL OF BEST CLASSIFIER FROM GROUP {" + groupId + "} OF CH");
		
		String[] eventLog = {
				String.valueOf(this.lastDriftOn), "RETRIEVAL FROM GROUP {"+groupId+"}", String.valueOf(0),
				String.valueOf(this.active.evaluator.getPerformanceMeasurements()[1].getValue()),
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""), // warning one
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""),
				String.valueOf(this.instancesSeen), String.valueOf(this.active.evaluator.getFractionIncorrectlyClassified()),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings().size(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getNumberOfActiveWarnings(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings(): "N/A"),
				(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.classifiersKeySet().toString(): "N/A"),
				"N/A", 
				"N/A" ,
				"N/A",
				"N/A",
				"N/A"};
		return eventLog;
	}

	public String[] getRecurringDriftEvent(Integer indexOfBestRankedInCH, int group) {
		logConsole(1, "RECURRING DRIFT RESET TO MODEL #" + CH.get(group).groupList.get(indexOfBestRankedInCH).historyIndex + " FROM GROUP " + group);
		String[] eventLog = { String.valueOf(this.lastDriftOn), "RECURRING DRIFT", String.valueOf(0),
				String.valueOf(this.active.evaluator.getPerformanceMeasurements()[1].getValue()),
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""), // warning one
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""),
				String.valueOf(this.instancesSeen), String.valueOf(this.active.evaluator.getFractionIncorrectlyClassified()),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings().size(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getNumberOfActiveWarnings(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings(): "N/A"),
				"N/A",
				String.valueOf(this.CH.get(group).groupList.get(indexOfBestRankedInCH).historyIndex),
				String.valueOf(this.CH.get(group).groupList.get(indexOfBestRankedInCH).createdOn),
				String.valueOf(this.topology.getExplicitlyFlushedInstancesSeen()),
			    String.valueOf(this.topology.getExplicitlyFlushedPrototypesCreated()),
				"DISABLED DUE TO COMPUTATIONAL COST"};
		return eventLog;
	}

	public String[] getFalseAlarmEvent() {
		/*
		 * False alarms fall into three categories:
		 * - Type 1: Active classifier error is lower than or equal to both CH and background learners.
		 * - Type 2 (EARLY_DRIFT_1): Fewer instances in warning window W than minWSizeForDrift.
		 * - Type 3 (EARLY_DRIFT_2): Fewer topology prototypes than minTopologySizeForDrift.
		 */
		String msg = "FALSE ALARM ON DRIFT SIGNAL";
		if (this.W.numInstances() < this.minWSizeForDriftOption.getValue()) {
			msg = "EARLY_DRIFT_1 - NOT ENOUGH EXAMPLES DURING WARNING";
		} else if (this.topology.getExplicitlyFlushedPrototypesCreated() < this.minTopologySizeForDriftOption.getValue()) {
			msg = "EARLY_DRIFT_2 - NOT ENOUGH PROTOTYPES";
		}
		
		logConsole(1, "FALSE ALARM: " + msg);
		String[] eventLog = { String.valueOf(this.lastDriftOn), msg,
				String.valueOf(0),
				String.valueOf(this.active.evaluator.getPerformanceMeasurements()[1].getValue()),
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""), // warning one
				this.driftDetectionMethodOption.getValueAsCLIString().replace("ADWINChangeDetector -a ", ""),
				String.valueOf(this.instancesSeen), String.valueOf(this.active.evaluator.getFractionIncorrectlyClassified()),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings().size(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getNumberOfActiveWarnings(): "N/A"),
				String.valueOf(!this.disableRecurringDriftDetectionOption.isSet() ? this.CH.getWarnings(): "N/A"),
				"N/A", "N/A", "N/A",
				"N/A",
				"N/A",
				"N/A"};
		        // these here added noise to the reports in the case of multipass
//				String.valueOf(this.topology.getInstancesSeenByLearner()),  
//				String.valueOf(this.topology.getNumberOfPrototypesCreated()),
//				String.valueOf(this.topology.getError())};
		return eventLog;
	}

	private boolean isEventLoggingEnabled() {
		return this.eventLogger != null && this.eventLogger.isEnabled();
	}

	public void logEvent(String[] eventFields) {
		if (this.eventLogger != null) {
			this.eventLogger.log(eventFields);
		}
	}

	///////////////////////////////////////
	//
	// AUX CLASSES
	// -----------------------------------
	
	/**
	 * Inner class that represents a single tree member of the ensemble. It contains
	 * some analysis information, such as the numberOfDriftsDetected,
	 */
	protected final class GroCHBaseLearner implements Serializable {
		private static final long serialVersionUID = 1L;
		public int indexOriginal;
		public int timesUsed;
		public long createdOn;
		public long instancesTrained;
		public long cumInstTrained; // considering recurrences
		public Classifier classifier;
		ArrayList<Instance> conceptBuffer;
		public boolean isBackgroundLearner;
		public boolean isOldLearner; // only for reference

		// these flags are still necessary at this level
		public boolean useDriftDetector;
		public boolean useRecurringLearner;

		// Bkg learner
		protected GroCHBaseLearner bkgLearner;
		protected double weight;  // weight for voting against it's background learner during warning if the option is enabled

		// Copy of main classifier at the beginning of the warning window for its copy in the Concept History
		protected Concept tmpCopyOfClassifier;

		// Statistics
		public BasicClassificationPerformanceEvaluator evaluator;

		// Internal statistics
		public DynamicWindowClassificationPerformanceEvaluator internalWindowEvaluator; // for bkg and CH classifiers
		protected double lastError;
		protected Window windowProperties;

		private void init(int indexOriginal, Classifier classifier,
				BasicClassificationPerformanceEvaluator evaluatorInstantiated, long instancesSeen, // boolean useBkgLearner,
				boolean useDriftDetector, boolean isBackgroundLearner, boolean useRecurringLearner, boolean isOldLearner,
				Window windowProperties, DynamicWindowClassificationPerformanceEvaluator internalEvaluator, 
				int timesUsed, long cumInstTrained) {

			this.weight = 1.0;
			this.indexOriginal = indexOriginal;
			this.createdOn = instancesSeen;  // creation of bkg learner or creation of active
			this.timesUsed = timesUsed;
			this.cumInstTrained = cumInstTrained;
			this.instancesTrained = 0;

			// only used if insertExamplesOnly is enabled
			if (insertExamplesOnlyOption.isSet()) this.conceptBuffer = new ArrayList<Instance>();

			this.classifier = classifier;
			this.evaluator = evaluatorInstantiated;
			
			this.useDriftDetector = useDriftDetector;
			
			this.isBackgroundLearner = isBackgroundLearner;
			this.useRecurringLearner = useRecurringLearner;
			if (useRecurringLearner) {
				this.windowProperties = windowProperties; // Window params
				this.isOldLearner = isOldLearner; // Recurring drifts
				this.internalWindowEvaluator = internalEvaluator; // only used in bkg and retrieved old classifiers
			}
		}



		public GroCHBaseLearner(int indexOriginal, Classifier classifier, BasicClassificationPerformanceEvaluator evaluatorInstantiated,
				long instancesSeen, boolean useDriftDetector, boolean isBackgroundLearner, boolean useRecurringLearner, boolean isOldLearner,
				Window windowProperties, DynamicWindowClassificationPerformanceEvaluator bkgInternalEvaluator, int timesUsed, long cumInstTrained) {
			init(indexOriginal, classifier, evaluatorInstantiated, instancesSeen, useDriftDetector, isBackgroundLearner,
					useRecurringLearner, isOldLearner, windowProperties, bkgInternalEvaluator, timesUsed, cumInstTrained);
		}

        /**
         *  This function resets the GroCH base classifiers.
		 *
		 *  The steps followed in this method can be seen below:
		 *
		 * - Step 2.1 Update window size in window properties depending on window size inheritance flag (entry parameter/Option)
		 * - Step 2.3 Move copy of active classifier made before warning to Concept History and reset.
		 *			  Its history ID will be the last one in the history (= size)
		 */
		public void reset() {
			logConsole(2, "RESET (WARNING OFF) IN MODEL #" + this.indexOriginal + ". Active warnings: " + CH.getNumberOfActiveWarnings());
			this.weight = 1.0;			
			this.instancesTrained = 0;

			if (insertExamplesOnlyOption.isSet()) {
				this.conceptBuffer = new ArrayList<Instance>();
			}
			
			// Transition to the best bkg or retrieved old learner
			if (this.bkgLearner != null) {
				if (this.useRecurringLearner) {
					this.tmpCopyOfClassifier = null; // reset tc.

					// 2.1 Update the internal evaluator properties
					this.bkgLearner.windowProperties.setSize(((this.bkgLearner.windowProperties.rememberWindowSize)
							? this.bkgLearner.internalWindowEvaluator.getWindowSize(this.bkgLearner.indexOriginal)
							: this.bkgLearner.windowProperties.windowDefaultSize));

					// 2.2 Inherit window properties / clear internal evaluator
					this.windowProperties = this.bkgLearner.windowProperties;
				}
				// 2.3 New active classifier is the best retrieved old classifier / clear background learner
				this.classifier = this.bkgLearner.classifier;
				this.evaluator = this.bkgLearner.evaluator;
				this.createdOn = this.bkgLearner.createdOn;
				this.timesUsed = 0;
				this.cumInstTrained = this.bkgLearner.cumInstTrained;
				this.bkgLearner = null;
				this.internalWindowEvaluator = null;

			} else {
				this.classifier.resetLearning();
				this.createdOn = instancesSeen;
			}
			this.evaluator.reset();
		}

		public void trainOnInstance(Instance instance) { // Line 5: (x,y) <- next(S)
			this.instancesTrained++;
			this.cumInstTrained++;
			if (insertExamplesOnlyOption.isSet()) this.conceptBuffer.add(instance);
			this.classifier.trainOnInstance(instance); // Line 6: ClassifierTrain(c, x, y)
		}
		
		/** Method called when replaying buffered examples into a Concept History learner. */
		public void trainOnInstance(Instance instance, boolean insertBuffer) { // Line 5: (x,y) <- next(S)
			this.instancesTrained++;
			this.cumInstTrained++;
			if (insertExamplesOnlyOption.isSet() & insertBuffer) this.conceptBuffer.add(instance);
			this.classifier.trainOnInstance(instance); // Line 6: ClassifierTrain(c, x, y)
		}

		public void updateWeight(boolean correctlyClassified, double punishingFactor) { // different to DWM as there is no period 
			if (correctlyClassified) this.weight = this.weight / punishingFactor; // punishingFactor < 0
			else this.weight = this.weight * punishingFactor;
		}
		
		public void resetWeight() {
			this.weight = 1.0;
		}

		public double[] getVotesForInstance(Instance instance) {
//			DoubleVector vote = new DoubleVector(this.classifier.getVotesForInstance(instance));
			return this.classifier.getVotesForInstance(instance);
		}
                                                                                                                                  		
		public void createInternalEvaluator() {
			// Add also an internal evaluator (window) in the bkgEvaluator
			this.internalWindowEvaluator = new DynamicWindowClassificationPerformanceEvaluator(
				this.windowProperties.getSize(), this.windowProperties.getIncrements(),
				this.windowProperties.getMinSize(), this.lastError,
				this.windowProperties.getDecisionThreshold(), true, this.windowProperties.getResizingPolicy(),
				this.indexOriginal, "created for active classifier in ensembleIndex #" + this.indexOriginal);
			this.internalWindowEvaluator.setEvaluatorType("ACTIVE");  // for debugging
			this.internalWindowEvaluator.reset();
		}
		
		 /**
		 * This method creates BKG Classifier in warning window
		 * The next steps are followed:
		 *  Step 1 Create a new bkgTree classifier
		 *  Step 2 Resets the evaluator
		 *  Step 3 Create a new bkgLearner object
		 * */
		public void createBkgClassifier(long lastWarningOn) {
		    
			// 1 Create a new bkgTree classifier
			Classifier bkgClassifier = this.classifier.copy();
			bkgClassifier.resetLearning();

			// 2 Resets the evaluator
			BasicClassificationPerformanceEvaluator bkgEvaluator = (BasicClassificationPerformanceEvaluator) this.evaluator.copy();
			bkgEvaluator.reset();
			logConsole(2, "Create estimator for BKG classifier in position: " + this.indexOriginal);
			
			// Add also an internal evaluator (window) in the bkgEvaluator
			DynamicWindowClassificationPerformanceEvaluator bkgInternalWindowEvaluator = null;
			if (this.useRecurringLearner) {
				bkgInternalWindowEvaluator = new DynamicWindowClassificationPerformanceEvaluator(
						this.windowProperties.getSize(), this.windowProperties.getIncrements(),
						this.windowProperties.getMinSize(), this.lastError,  // last error from active classifier also for bkg (for resizing policies > -1)
						this.windowProperties.getDecisionThreshold(), true, this.windowProperties.getResizingPolicy(),
						this.indexOriginal, "created for BKG classifier in ensembleIndex #" + this.indexOriginal);
				bkgInternalWindowEvaluator.setEvaluatorType("BKG");  // for debugging
				bkgInternalWindowEvaluator.reset();
			}

			// 4 Create a new bkgLearner object
			this.bkgLearner = new GroCHBaseLearner(this.indexOriginal, bkgClassifier, 
					bkgEvaluator, lastWarningOn, this.useDriftDetector,
					true, this.useRecurringLearner, false, this.windowProperties, bkgInternalWindowEvaluator, 0, 0);
		}

		/**
		* This method saves a backup of the active classifier that raised a warning
		* to be stored in the Concept History in case of drift.
		*
		* The next steps are followed:
	    	*  Step 1 Update last error before warning of the active classifier. This error is the total fraction of examples
	    	* 		incorrectly classified this classifier was active until now.]
		*  Step 2 Copy Base learner for Concept History in case of Drift and store it temporal object.
		*	 First, the internal evaluator will be null. It doesn't get initialized till once in the Concept History
		*		and the first warning arises. See it in initWarningWindow
		*  Step 3 Add the classifier accumulated error (from the start of the classifier) from the iteration before the warning
		*  A simple concept to be stored in the concept history that doesn't have a running learner.
		*  This doesn't train. It keeps the classifier as it was at the beginning of the training window to be stored in case of drift.
		*/
		public void saveCurrentConcept(long instancesSeen) {
			// step 1
			this.lastError = this.evaluator.getFractionIncorrectlyClassified();
			// step 2
			GroCHBaseLearner tmpConcept = new GroCHBaseLearner(this.indexOriginal, this.classifier.copy(),
					(BasicClassificationPerformanceEvaluator) this.evaluator.copy(), this.createdOn, this.useDriftDetector,
					true, useRecurringLearner, true, this.windowProperties.copy(), null, 0, this.cumInstTrained);
			// step 3
			logConsole(2, "Created TMP copy of active classifier when trained with " + tmpConcept.cumInstTrained + " examples");
			this.tmpCopyOfClassifier = new Concept(tmpConcept, this.createdOn,
					this.evaluator.getPerformanceMeasurements()[0].getValue(), instancesSeen);   // IMP: It saves the acummulated error
			this.tmpCopyOfClassifier.setErrorBeforeWarning(this.lastError);
		}
		
		public void resetConceptBuffer() {
			this.conceptBuffer = new ArrayList<Instance>();			
		}
	}

	protected class Concept implements Serializable {
		private static final long serialVersionUID = 1L;
		protected int ensembleIndex; // position that it had in the ensemble when this supports many active classifiers.
		protected int historyIndex; // id in concept history

		// Stats
		protected long createdOn;
		protected long instancesSeen;
		protected double classifiedInstances;
		protected double errorBeforeWarning;

		// Learner
		public GroCHBaseLearner ConceptLearner;

		// Constructor
		public Concept(GroCHBaseLearner ConceptLearner, long createdOn, double classifiedInstances, long instancesSeen) {
			// Extra info
			this.createdOn = createdOn;
			this.instancesSeen = instancesSeen;
			this.classifiedInstances = classifiedInstances;
			this.ensembleIndex = ConceptLearner.indexOriginal;

			// Learner
			this.ConceptLearner = ConceptLearner;
		}

		public void setHistoryID(int id) {
			this.historyIndex = id;
		}
		
		public void addModelToInternalEvaluator(int ensemblePos, double lastError, int windowSize) {
			this.ConceptLearner.internalWindowEvaluator.addModel(ensemblePos, lastError, windowSize);
		}
		
		public void deleteModelFromInternalEvaluator(int ensemblePos) {
			this.ConceptLearner.internalWindowEvaluator.deleteModel(ensemblePos);
		}
		
		/* The base learner ePos and its window ePW refer to the applicable concept that will be compared from this point to this concept. */
		public void newInternalWindow(GroCHBaseLearner ePos, Window ePW) {
			// Internal windows for CH classifiers during warning. These compare to the active learner (for cases where resizing policy > -1)
			DynamicWindowClassificationPerformanceEvaluator tmpInternalWindow =
					new DynamicWindowClassificationPerformanceEvaluator(ePW.getSize(), ePW.getIncrements(),ePW.getMinSize(),
							ePos.lastError, ePW.getDecisionThreshold(), ePW.getDynamicWindowInOldClassifiersFlag(), ePW.getResizingPolicy(),
							ePos.indexOriginal, "created for old-retrieved classifier in ensembleIndex #" + ePos.indexOriginal);
			tmpInternalWindow.setEvaluatorType("CH");
			tmpInternalWindow.reset();
			this.setInternalEvaluator(tmpInternalWindow);
		}
		
		public int getAmountOfApplicableModels() {
			return this.ConceptLearner.internalWindowEvaluator.getAmountOfApplicableModels();
		}
		
		public void addResultToInternalEvaluator(InstanceExample inst, double[] voteRef) {
			this.ConceptLearner.internalWindowEvaluator.addResult(inst, voteRef);
		}

		public GroCHBaseLearner getBaseLearner() {
			return this.ConceptLearner;
		}
		
		// Getters
		
		public int getEnsembleIndex() {
			return this.ensembleIndex;
		}

		public int getHistoryIndex() {
			return this.historyIndex;
		}
		
		public DynamicWindowClassificationPerformanceEvaluator getInternalEvaluator() {
			return this.ConceptLearner.internalWindowEvaluator;
		}
		
		public long getCreatedOn() {
			return this.createdOn;
		}

		
		public long getTimesUsed() {
			return this.ConceptLearner.timesUsed;
		}
		
		public long getNumberOfTrainingExamples() {
			return this.ConceptLearner.cumInstTrained;
		}

		// Setters
		public void setErrorBeforeWarning(double value) {
			this.errorBeforeWarning = value;
		}
		
		public void setInternalEvaluator(DynamicWindowClassificationPerformanceEvaluator intEval) {
			this.ConceptLearner.internalWindowEvaluator = intEval;
		}
		
	}
	
	/** 
	 * A topology represents an state of the data stream. 
	 * The state is represented by a set of prototypes (or cluster centers) which, all together (not each center), 
	 *  define a group of classifiers (a group of concepts). This is, there is an n to 1 relationship between prototypes (centers) to each group. 
	 *  And each group contains n classifiers.
	 * */
	protected class Topology implements Cloneable, Serializable {
		
		private static final long serialVersionUID = 1L;
		protected GNG learner;
		protected Instances buffer;
		private Instance auxInst;
		private int id;
		private Integer[] attributeSubset;
		private boolean useAttributeSubset;
		private boolean trainsOnline;
		private ArrayList<Instance> offlineTrainingBuffer;
		private long instancesAtLastExplicitFlush;
		private int prototypesAtLastExplicitFlush;
		private boolean hasExplicitlyFlushedOnce;
		Instances subsetHeaders;
		private boolean useMahalanobisObj;
		private Attribute[] subsetAttributes;

		public Topology(ClassOption topologyLearnerOption, Integer[] topologyAttributeSubset, MahalanobisDistanceSingleMatrix m_dist, boolean trainsOnline) {
			this.learner = (GNG) getPreparedClassOption(topologyLearnerOption);
			this.id = NEXT_TOPOLOGY_ID.getAndIncrement();
			this.trainsOnline = trainsOnline;
			if (hasConfiguredAttributeSubset(topologyAttributeSubset)) {
				this.attributeSubset = topologyAttributeSubset;
				this.useAttributeSubset = true;
			} else {
				this.useAttributeSubset = false;
			}
			this.useMahalanobisObj = true;
			this.learner.setMahalanobisDistObj(m_dist);
			if (!GroCH.this.multiPassTopologyTrainingOption.isSet()) {
				this.learner.setKeepReceivedPatterns(false);
			}
		}

		public void trainUntilFulfillingStoppingCriteria() {
			if (!this.trainsOnline) {
				trainFromBuffer();
			}
			if (this.learner != null) {
				this.learner.trainUntilFulfilled();
			}
		}

		public Topology(ClassOption topologyLearnerOption, Integer[] topologyAttributeSubset, boolean trainsOnline) {
			this.learner = (GNG) getPreparedClassOption(topologyLearnerOption);
			this.id = NEXT_TOPOLOGY_ID.getAndIncrement();
			this.trainsOnline = trainsOnline;
			if (hasConfiguredAttributeSubset(topologyAttributeSubset)) {
				this.attributeSubset = topologyAttributeSubset;
				this.useAttributeSubset = true;
			} else {
				this.useAttributeSubset = false;
			}
			if (!GroCH.this.multiPassTopologyTrainingOption.isSet()) {
				this.learner.setKeepReceivedPatterns(false);
			}
		}

		public Topology(Integer[] topologyAttributeSubset, boolean trainsOnline) {
			logConsole(2, "Creating topology container without learner.");
			this.learner = null;
			this.trainsOnline = trainsOnline;
			this.id = NEXT_TOPOLOGY_ID.getAndIncrement();
			if (hasConfiguredAttributeSubset(topologyAttributeSubset)) {
				this.attributeSubset = topologyAttributeSubset;
				this.useAttributeSubset = true;
			} else {
				this.useAttributeSubset = false;
			}
		}

		protected void resetId() {
			this.id = NEXT_TOPOLOGY_ID.getAndIncrement();
		}

		protected void resetLearningImpl() {
			if (!this.trainsOnline) {
				this.offlineTrainingBuffer = new ArrayList<Instance>();
			}
			this.instancesAtLastExplicitFlush = 0L;
			this.prototypesAtLastExplicitFlush = 0;
			this.hasExplicitlyFlushedOnce = false;
			if (this.learner != null) {
				this.learner.resetLearningImpl();
			} else if (this.buffer != null && this.buffer.numInstances() > 0) {
				this.buffer.delete();
			}
		}

		private void flushBufferChunk() {
			if (this.offlineTrainingBuffer == null || this.offlineTrainingBuffer.isEmpty()) {
				return;
			}
			if (this.learner != null) {
				for (int i = 0; i < this.offlineTrainingBuffer.size(); i++) {
					this.learner.trainOnInstanceImpl(this.offlineTrainingBuffer.get(i));
				}
			} else {
				for (int i = 0; i < this.offlineTrainingBuffer.size(); i++) {
					Instance buffered = this.offlineTrainingBuffer.get(i);
					if (this.buffer == null) {
						this.buffer = new Instances((buffered.copy()).dataset());
						this.buffer.delete();
					}
					this.buffer.add(buffered);
				}
			}
			this.offlineTrainingBuffer.clear();
		}

		public void trainOnInstanceImpl(Instance inst) {
			Instance trainingInstance = inst.copy();
			if (this.useAttributeSubset) {
				trainingInstance = applyAttributeSubset(trainingInstance);
			}
			if (this.auxInst == null) {
				this.auxInst = trainingInstance.copy();
				if (this.useMahalanobisObj && this.learner != null) {
					this.learner.setAuxInstance(trainingInstance.copy());
				}
			}

			if (!this.trainsOnline) {
				if (this.offlineTrainingBuffer == null) {
					this.offlineTrainingBuffer = new ArrayList<Instance>();
				}
				this.offlineTrainingBuffer.add(trainingInstance);
				int maxBuf = GroCH.this.maxTopologyBufferOption.getValue();
				if (maxBuf > 0
						&& !GroCH.this.multiPassTopologyTrainingOption.isSet()
						&& this.learner != null
						&& this.offlineTrainingBuffer.size() >= maxBuf) {
					flushBufferChunk();
				}
			} else {
				if (this.learner != null) {
					this.learner.trainOnInstanceImpl(trainingInstance);
				} else {
					if (this.buffer == null) {
						this.buffer = new Instances((trainingInstance.copy()).dataset());
						this.buffer.delete();
					}
					this.buffer.add(trainingInstance);
				}
			}
		}

		public void trainFromBuffer() {
			int pending = (this.offlineTrainingBuffer != null) ? this.offlineTrainingBuffer.size() : 0;
			logConsole(2, "THE BUFFER HAS " + pending + " INSTANCES.");
			flushBufferChunk();
			logConsole(2, "Trained with " + pending + " examples");
			this.offlineTrainingBuffer = new ArrayList<Instance>();
			this.hasExplicitlyFlushedOnce = true;
			this.instancesAtLastExplicitFlush = getInstancesSeenByLearner();
			this.prototypesAtLastExplicitFlush = getNumberOfPrototypesCreated();
		}

		protected int getNumberOfPrototypesCreated() {
			if (this.learner != null) {
				return this.learner.getNumberOfPrototypesCreated();
			} else if (this.buffer == null) {
				return 0;
			} else {
				logConsole(2, "Warning: topology learner disabled; returning buffered instance count instead of prototypes.");
				return this.buffer.numInstances();
			}
		}

		protected int getExplicitlyFlushedPrototypesCreated() {
			if (this.trainsOnline) {
				return getNumberOfPrototypesCreated();
			}
			return this.hasExplicitlyFlushedOnce ? this.prototypesAtLastExplicitFlush : 0;
		}

		protected long getExplicitlyFlushedInstancesSeen() {
			if (this.trainsOnline) {
				return getInstancesSeenByLearner();
			}
			return this.hasExplicitlyFlushedOnce ? this.instancesAtLastExplicitFlush : 0L;
		}
		
		protected Instances prototypesToUnsupervisedInstances(ArrayList<GUnit> tmpPrototypes) {
			Instances tmp = new Instances ((this.auxInst.copy()).dataset());
			tmp.delete();
			Instance inst = null;

			for(GUnit prototype: tmpPrototypes) {
				inst = (Instance) this.auxInst.copy();
				for (int j = 0; j < prototype.w.length; j++) {
					inst.setValue(j, prototype.w[j]);
				}
				tmp.add(inst);
			}
			return tmp;
		}
		
		public Instances getPrototypes() {
			if (this.learner != null) return prototypesToUnsupervisedInstances(this.learner.getS()); 
			else return getBuffer();
		}
		
		public Instances getBuffer() {
			return this.buffer;
		}
		
		public void setLearner (GNG newLearner) {
			this.learner = (GNG) newLearner;
		}
		
		public Attribute [] getSubsetAttributes() {
			return this.subsetAttributes;
		}
		
		public GNG getLearner () {
			return this.learner;
		}
		
		public double getError() {
			if (this.learner != null) return this.learner.getQuantizationError();
			else return -1.0;
		}
		
		public long getInstancesSeenByLearner() {
			if (this.learner != null) return this.learner.getInstancesSeen();
			else return this.buffer.numInstances();
		}
		
		public int getLearnerId() {
			if (this.learner != null) return this.learner.id;
			else return -1;
		}
		
		public void setBuffer(Instances buff) {
			this.buffer = new Instances (buff.get(0).copy().dataset());
			for(int i = 0; i < buff.numInstances(); i++) {
				this.buffer.add(buff.get(i));
			} 
		}
		
		@Override
		protected Topology clone() {
		    try {
	    		Topology cloned = (Topology) super.clone();
	    		if (cloned.getLearner() != null) 
	    			cloned.setLearner(cloned.getLearner().clone());
	    		else if(cloned.getBuffer() != null && cloned.getNumberOfPrototypesCreated() > 0) 
	    			cloned.setBuffer(cloned.getBuffer());
	    		if (this.auxInst != null) {
	    			cloned.auxInst = (Instance) this.auxInst.copy();
	    		}
	    		if (this.offlineTrainingBuffer != null) {
	    			cloned.offlineTrainingBuffer = new ArrayList<Instance>(this.offlineTrainingBuffer.size());
	    			for (Instance inst : this.offlineTrainingBuffer) {
	    				cloned.offlineTrainingBuffer.add((Instance) inst.copy());
	    			}
	    		} else {
	    			cloned.offlineTrainingBuffer = new ArrayList<Instance>();
	    		}
	    		cloned.instancesAtLastExplicitFlush = this.instancesAtLastExplicitFlush;
	    		cloned.prototypesAtLastExplicitFlush = this.prototypesAtLastExplicitFlush;
	    		cloned.hasExplicitlyFlushedOnce = this.hasExplicitlyFlushedOnce;
	    		return cloned;
			} catch (CloneNotSupportedException e) {
				throw new AssertionError(e);
			}
		}

		private Instance applyAttributeSubset(Instance inst) {
			double classValueAux = inst.classValue();
			Instances subSetHeadersAux = new Instances(inst.dataset());
			int[] v_pos = new int[this.attributeSubset.length + 1];
			Attribute[] v_att = new Attribute[this.attributeSubset.length + 1];
			double[] v_val = new double[this.attributeSubset.length + 1];
			for (int j = 0; j <= this.attributeSubset.length; j++) {
				v_pos[j] = j;
				if (j < this.attributeSubset.length) {
					int attrIdx = this.attributeSubset[j];
					if (attrIdx >= 0 && attrIdx < inst.classIndex()) {
						v_val[j] = inst.value(attrIdx);
						v_att[j] = inst.attribute(attrIdx);
					} else {
						throw new IllegalArgumentException(
								"Invalid topology attribute index " + attrIdx + " (classIndex=" + inst.classIndex() + ")");
					}
				} else {
					v_val[j] = inst.classValue();
					v_att[j] = inst.classAttribute();
				}
			}
			inst = new InstanceImpl(1, v_val, v_pos, v_pos.length);

			if (this.subsetHeaders == null) {
				this.subsetHeaders = subSetHeadersAux;
				this.subsetHeaders.setAttributes(v_att);
				this.subsetHeaders.setClassIndex(v_att.length - 1);
				this.subsetAttributes = v_att;
			}
			inst.setDataset(this.subsetHeaders);
			inst.setClassValue(inst.numAttributes() - 1, classValueAux);
			return inst;
		}
	}

	
	protected class Group implements Serializable {
		private static final long serialVersionUID = 1L;
		int id;
		Topology conceptCluster;
		public ConcurrentHashMap<Integer, Concept> groupList; // List of concepts per group

		public Group(int id, Topology top, Integer [] attributeSubset) {
			this.id = id; // nextID();
			this.conceptCluster = top;
			this.groupList = new ConcurrentHashMap<Integer, Concept>();
		}

// 		// this wouldn't need to be refactored for cases when the concept learner of the topology is disabled
		
		public void init(Instances tmpPrototypes) {
			for (int instPos = 0; instPos < tmpPrototypes.size(); instPos++) {
				this.conceptCluster.trainOnInstanceImpl(tmpPrototypes.get(instPos));
			}
		}

		public GroCHBaseLearner copyConcept(int key) {
			GroCHBaseLearner orig = this.groupList.get(key).getBaseLearner();
			orig.timesUsed++;
			GroCHBaseLearner aux = new GroCHBaseLearner(orig.indexOriginal, orig.classifier.copy(),
					(BasicClassificationPerformanceEvaluator) orig.evaluator.copy(), orig.createdOn, orig.useDriftDetector,
					orig.isBackgroundLearner, orig.useRecurringLearner, orig.isOldLearner,
					orig.windowProperties != null ? orig.windowProperties.copy() : null, null, 0, orig.cumInstTrained);
			return aux;
		}

		// Getters
		public int getID() {
			return this.id;
		}

		public Instances getTopologyPrototypes() {
			return this.conceptCluster.getPrototypes(); // these instances don't belong to a class (unsupervised)
		}

		public double[][] getTopologyPrototypeWeights() {
			if (this.conceptCluster.getLearner() != null) {
				return this.conceptCluster.getLearner().getPrototypeWeights();
			}
			return null;
		}
		
		public void setConceptCluster(Topology topology2) {
			this.conceptCluster = topology2;
		}
		
		public Topology getConceptCluster() {
			return this.conceptCluster;
		}
		
		public Concept getConcept(int id) {
			return groupList.get(id);
		}
		
		public Collection<Concept> values(){
			return this.groupList.values();
		}
		
		public void put(int idx, Concept learner) {
			this.groupList.put(idx, learner);
		}
		
		public void remove(int learnerID) {
			this.groupList.remove(learnerID);
		}
		
		public ArrayList<Integer> keys() {
			return Collections.list(this.groupList.keys());
		}
	
	}

	/***
	 * Static and concurrent for all DTs that run in parallel Concept_history = (list of concept_representations)
	 */
	protected class ConceptHistory implements Serializable {
		
		private static final long serialVersionUID = 1L;
		boolean useTopologyAttributeSubset;
		Integer [] topologyAttributeSubset; 
		double maxDistanceThreshold;
		String distanceMetric;
		boolean computeSingleMatrix;
		MahalanobisDistanceSingleMatrix m_dist;  // only useful here if computeSingleMatrix = True
		ConceptDistance distanceStrategy;
		protected boolean debugNN = true;

		// Concurrent Concept History List
		protected HashMap<Integer, Group> history; // now this is a list of groups

		// List of ensembles with an active warning used as to determine if the history list evaluators should be in use
		protected HashMap<Integer, Boolean> classifiersOnWarning;
		
		
		public ConceptHistory(double distThreshold, Integer [] topologyAttributeSubset, 
				String distanceMetric, String matrixModality, String [] preTrainDatasetPaths) {
			this.history = new HashMap<Integer, Group>();
			this.classifiersOnWarning = new HashMap<Integer, Boolean>();
			this.maxDistanceThreshold = distThreshold;
			this.topologyAttributeSubset = topologyAttributeSubset;
			this.distanceMetric = distanceMetric;
			this.computeSingleMatrix = matrixModality.equals("1 matrix only");
			boolean hasPretrain = preTrainDatasetPaths != null && preTrainDatasetPaths.length > 0
					&& !preTrainDatasetPaths[0].trim().isEmpty() && !"-1".equals(preTrainDatasetPaths[0].trim());
			if (hasConfiguredAttributeSubset(this.topologyAttributeSubset)) {
				this.useTopologyAttributeSubset = true;
				if (this.computeSingleMatrix && hasPretrain) this.m_dist = new MahalanobisDistanceSingleMatrix(preTrainDatasetPaths, this.topologyAttributeSubset);
			} else {
				if (this.computeSingleMatrix && hasPretrain) this.m_dist = new MahalanobisDistanceSingleMatrix(preTrainDatasetPaths);
			}
			if (this.distanceMetric.equals("Euclidean")) {
				this.distanceStrategy = new EuclideanConceptDistance(this.debugNN);
			} else if (this.distanceMetric.equals("Mahalanobis")) {
				this.distanceStrategy = (this.computeSingleMatrix && this.m_dist != null)
						? this.m_dist
						: new PerGroupMahalanobisDistance();
			}
		}

		public void printTopologies() {
			for (Group g : this.history.values()) {
				logConsole(2, "Learner ID: " + g.getConceptCluster().getLearnerId()
						+ ", TOP ID: " + g.getConceptCluster().id
						+ ", prototypes in group " + g.getID() + ": " + g.getTopologyPrototypes().numInstances());
			}
		}
		
		public GroCHBaseLearner copyConcept(int group, int key) {
			GroCHBaseLearner aux = history.get(group).copyConcept(key);
			return aux;
		}
		
		public int getNumberOfActiveWarnings() {
			int count = 0;
			for (Boolean value : classifiersOnWarning.values()) if (value) count++;
			return count;
		}
		
		/**
		 * When the concept is added the first time, it doesn't have applicable classifiers.
		 * They are not inserted until the first warning. So the Concept History only runs over warning windows.
		 */
		public void updateHistoryErrors(Instance inst) {
			for (int historyGroup : this.history.keySet()) {
				for (Concept learner : this.history.get(historyGroup).groupList.values()) {
					DoubleVector oldLearnerVote = new DoubleVector(learner.ConceptLearner.getVotesForInstance(inst));
					if (learner.getInternalEvaluator() != null && learner.getInternalEvaluator().getAmountOfApplicableModels() > 0)
						learner.addResultToInternalEvaluator(new InstanceExample(inst), oldLearnerVote.getArrayRef());
				}
			}
		}
		
		
		/**
		 * This updates the error of CH classifiers with warning.
		 * The next steps are followed:
		 * - 1 It turns on windows flag in the Concept History.
		 * 		Also, if the Concept History is ready and it contains old classifiers,
		 * 		it adds both prior estimation and window size to each concept history learner.
		 * - 2 If the concept internal evaluator has been initialized for any other classifier on warning,
		 * 		add window size and last error of current classifier on warning.
		 * - 3 Otherwise, initialize a new internal evaluator for the concept
		 *
		 * @param ensemblePos ensemble index of the base classifier
		 * @param ePos base classifier wrapper
		 * @param lastError error of the base classifier prior to warning onset
		 */
		public void increaseNumberOfWarnings(int ensemblePos, GroCHBaseLearner ePos, double lastError) {
			this.classifiersOnWarning.put(ePos.indexOriginal, true);
			
			Window ePW = ePos.windowProperties;
			if (history != null && history.size() > 0) {
				// Register as an active warning comparison across all Concept History groups
				for (int historyGroup : history.keySet()) {
					for (Concept learner : history.get(historyGroup).groupList.values()) {
						if (learner.getInternalEvaluator() != null) { // Step 2
							logConsole(2, "ADDING VALUES TO INTERNAL EVALUATOR OF CONCEPT "+learner.historyIndex+" IN POS "+ePos.indexOriginal);
							learner.addModelToInternalEvaluator(ensemblePos, lastError, ePW.windowSize);

						} else { // Step 3: Otherwise, initialize a new internal evaluator for the concept
							learner.newInternalWindow(ePos, ePW);
						}
					}
				}
			}
		}
		
		/**
		 * Decrements active warning tracking in the Concept History and clears unused internal evaluators.
		 */
		public void decreaseNumberOfWarnings(int ensemblePos) {
			this.classifiersOnWarning.put(ensemblePos, false);
			if (this.history != null && this.history.size() > 0) {
				for (int historyGroup : history.keySet()) {
					for (Concept learner : this.history.get(historyGroup).values()) {
						if (learner.getInternalEvaluator() != null && learner.getInternalEvaluator().containsIndex(ensemblePos)) {
							learner.deleteModelFromInternalEvaluator(ensemblePos);
							if (learner.getAmountOfApplicableModels() == 0) learner.setInternalEvaluator(null);
						}
					}
				}
			}
		}
		
		/** Creation of new group and pushing of this to the CH
		protected void createNewGroup(int groupId, Instances tmpPrototypes, ClassOption learnerOption) { // , Topology newTopology) {
			Group g = new Group(groupId, learnerOption);
			g.init(tmpPrototypes);
			this.history.put(groupId, g); // the id is there twice to keep track of it and for testing purposes.
		}*/
		protected void createNewGroup(int groupId,  Topology top, Integer [] topSubset) {
			Group g = new Group(groupId, top, topSubset);
			
			
			this.history.put(groupId, g); // the id is there twice to keep track of it and for testing purposes.
		}
		
		public boolean hasGroups() {
			return (this.history.size() > 0);
		}
		
		/**
		 * This method receives the current list of training examples received during
		 * the warning window and checks what's the closest group.
		 */
		protected ArrayList<Integer> findGroups(Instances w, boolean usingPrototypesFlag, boolean mc) {
			double min = Double.MAX_VALUE;
			double dist = 0;
			HashMap<Double, Integer> groupsDistance = new HashMap<Double, Integer>();
			Instances w1 = new Instances(w);
			
			if (this.useTopologyAttributeSubset && !usingPrototypesFlag) {
				for (int i = 0; i < w1.numInstances(); i++) 
					w1.set(i, this.history.get(0).getConceptCluster().applyAttributeSubset(w1.get(i).copy()));
				w1.setAttributes(this.history.get(0).getConceptCluster().getSubsetAttributes());
				w1.setClassIndex(w1.get(0).numAttributes() - 1);
			}
			
			logConsole(2, "There were " + w1.numInstances() + " examples or prototypes for comparison to the CH topologies. There are " + this.history.size() + " groups.");
			double[][] w1Matrix = this.distanceStrategy.prepareQuery(w1);
			
			for (Group g : this.history.values()) {
				double[][] bWeights = g.getTopologyPrototypeWeights();
				Instances bProtos = (w1Matrix != null && bWeights != null) ? null : g.getTopologyPrototypes();
				dist = this.distanceStrategy.distance(w1, w1Matrix, bProtos, bWeights);
				if (this.distanceMetric.equals("Mahalanobis")) {
					logConsole(2, String.format("Mahalanobis distance between matrices is %.4f", dist));
				}
				logConsole(2, "  Group " + g.getID() + " distance: " + String.format("%.4f", dist) + " (prototypes=" + g.getTopologyPrototypes().numInstances() + ", classifiers=" + g.groupList.size() + ")");

				if ((dist < this.maxDistanceThreshold) & ((dist < min) || mc)) {
					if (!mc) groupsDistance.clear();
					min = dist;
					groupsDistance.put(dist, g.getID());
				}
			} 
			ArrayList<Integer> groups = null;
			if (groupsDistance.size() <= 1)  groups = new ArrayList<>(groupsDistance.values());
			else groups = new ArrayList<>(new TreeMap<Double, Integer>(groupsDistance).values());
			
			if (groups.size() == 0) groups.add(-1);
			assert mc | groups.size() == 1;
			assert ((groups.get(0) == -1) && (groups.size() == 1)) | (groups.get(0) >= 0);
			
			logConsole(1, "FindGroup: min_dist=" + String.format("%.4f", min) + " (threshold sigma=" + this.maxDistanceThreshold + ") -> Matched Group: " + (groups.get(0) != -1 ? groups.get(0) : "None"));
			return groups;
		}
		
		public int size() {
			return this.history.size();
		}
		
		
		/**
		 * This returns a HashMap of keySets per groups created
		 * */	
		public HashMap<Integer, Set<Integer>> classifiersKeySet(){
			HashMap<Integer, Set<Integer>> keySets = new HashMap<Integer, Set<Integer>>();
			for (Integer key: this.history.keySet()) {
				keySets.put(key, this.history.get(key).groupList.keySet());
				// for debugging
			}	
			return keySets;
		}
		
		private Group get(int key) {
			return this.history.get(key);
		}
		
		public HashMap<Integer, Boolean> getWarnings() {
			return this.classifiersOnWarning;
		}
		
		public Topology copyTopologyFromGroup(int key) {
			return this.get(key).getConceptCluster().clone();
		}
				
		public void setGroupTopology(int groupID, Topology top) {
			this.history.get(groupID).setConceptCluster(top); // line 26
		}
		
		public void addLearnerToGroup(int groupID, Concept learner) {
			this.history.get(groupID).put(learner.historyIndex, learner); // line 28
		}
		
		/** This method trains a set of examples over a classifier in the concept history*/
		public void trainGroupLearner(int groupID, int classifierID, ArrayList<Instance> conceptBuffer) {
			logConsole(2, "inst Trained before buffer:" + this.history.get(groupID).getConcept(classifierID).getBaseLearner().instancesTrained);
			Concept cnpt = this.history.get(groupID).getConcept(classifierID);
			for (int i = 0; i < conceptBuffer.size(); i++) {
				cnpt.getBaseLearner().trainOnInstance(conceptBuffer.get(i), false);
			} 
			logConsole(2, "Internal concept buffer CH was: "+cnpt.getBaseLearner().conceptBuffer.size());
			cnpt.getBaseLearner().resetConceptBuffer();
			logConsole(2, "Internal concept buffer CH now is: "+cnpt.getBaseLearner().conceptBuffer.size());
			cnpt = null;
			conceptBuffer = new ArrayList<Instance>();
			logConsole(2, "inst Trained after buffer:" + this.history.get(groupID).getConcept(classifierID).getBaseLearner().instancesTrained);
		}
		
		public void removeLearnerFromGroup(int groupID, Integer learnerID) {
			this.history.get(groupID).remove(learnerID);
		}
		
		public Collection<Concept> getConceptsFromGroup(int groupID){
			return this.get(groupID).values();
		}
		
		public ArrayList<Integer> getConceptKeySetFromGroup(int groupID){
			return this.get(groupID).keys();
		}
		
		public HashMap<Integer, Double> getConceptAgesFromGroup(int groupID){
			HashMap<Integer, Double> conceptAgesMapping = new HashMap<Integer, Double>();
			for (int key: this.get(groupID).keys()) {
				conceptAgesMapping.put(key, (double) this.get(groupID).getConcept(key).getCreatedOn());
			} 
			return conceptAgesMapping;
		}
		
		public HashMap<Integer, Double> getConceptAgesFromGroupSubset(int groupID, ArrayList<Integer> subset){
			logConsole(2, "Subset of classfiers is: " + subset.toString());
			HashMap<Integer, Double> conceptAgesMapping = new HashMap<Integer, Double>();
			for (int key: this.get(groupID).keys()) {
				if (subset.contains(key)) {
					conceptAgesMapping.put(key, (double) this.get(groupID).getConcept(key).getCreatedOn());
				}
			} 
			logConsole(2, "Ages (createdOn) Mapping for a subset of classifiers: " + conceptAgesMapping.toString());
			return conceptAgesMapping;
		}
		
		public HashMap<Integer, Double> getConceptTimesUsedFromGroup(int groupID){
			HashMap<Integer, Double> conceptTimesUsedMapping = new HashMap<Integer, Double>();
			for (int key: this.get(groupID).keys()) {
				conceptTimesUsedMapping.put(key, (double) this.get(groupID).getConcept(key).getTimesUsed());
			} 
			return conceptTimesUsedMapping;
		}
		
		/** Get number of examples trained in each classifierr*/
		public HashMap<Integer, Double> getConceptExamplesFromGroup(int groupID){
			HashMap<Integer, Double> conceptTimesUsedMapping = new HashMap<Integer, Double>();
			for (int key: this.get(groupID).keys()) {
				conceptTimesUsedMapping.put(key, (double) this.get(groupID).getConcept(key).getNumberOfTrainingExamples());
			} 
			return conceptTimesUsedMapping;
		}
		
		
		
		
		public HashMap<Integer, Double> getConceptLastTimeUsedFromGroup(int groupID){
			HashMap<Integer, Double> conceptLastTimeUsed = new HashMap<Integer, Double>();
			for (int key: this.get(groupID).keys()) {
				conceptLastTimeUsed.put(key, (double) this.get(groupID).getConcept(key).instancesSeen);
			} 
			return conceptLastTimeUsed;
		}
		
		public HashMap<Integer, Double> getConceptLastTimeUsedFromGroupSubset(int groupID, ArrayList<Integer> subset){
			logConsole(2, "Subset of classfiers is: " + subset.toString());
			HashMap<Integer, Double> conceptLastTimeUsed = new HashMap<Integer, Double>();
			for (int key: this.get(groupID).keys()) {
				if (subset.contains(key)) {
					conceptLastTimeUsed.put(key, (double) this.get(groupID).getConcept(key).instancesSeen);
				}
			} 
			logConsole(2, "Last Time Reused (instancesSeen) Mapping: " + conceptLastTimeUsed.toString());
			return conceptLastTimeUsed;
		}				
	}
	

	/** Window-related parameters for classifier internal comparisons during the warning window */
	protected class Window implements Serializable {
		private static final long serialVersionUID = 1L;
		int windowSize;
		int windowDefaultSize;
		int windowIncrements;
		int minWindowSize;
		int windowResizePolicy;
		double decisionThreshold;
		boolean rememberWindowSize;
		boolean backgroundDynamicWindowsFlag;

		public Window(int windowSize, int windowIncrements, int minWindowSize, double decisionThreshold,
				boolean rememberWindowSize, boolean backgroundDynamicWindowsFlag, int windowResizePolicy) {
			this.windowSize = windowSize;
			// the default size of a window could change overtime if there is window size inheritance enabled
			this.windowDefaultSize = windowSize;
			this.windowIncrements = windowIncrements;
			this.minWindowSize = minWindowSize;
			this.decisionThreshold = decisionThreshold;
			this.backgroundDynamicWindowsFlag = backgroundDynamicWindowsFlag;
			this.windowResizePolicy = windowResizePolicy;
			this.rememberWindowSize = rememberWindowSize;
		}

		public Window copy() {
			return new Window(this.windowSize, this.windowIncrements, this.minWindowSize, this.decisionThreshold,
					this.rememberWindowSize, this.backgroundDynamicWindowsFlag, this.windowResizePolicy);
		}

		public int getSize() {
			return this.windowSize;
		}

		public void setSize(int windowSize) {
			this.windowSize = windowSize;
		}

		public int getIncrements() {
			return this.windowIncrements;
		}

		public void setIncrements(int windowIncrements) {
			this.windowIncrements = windowIncrements;
		}

		public int getDefaultSize() {
			return this.windowDefaultSize;
		}

		public void setDefaultSize(int windowDefaultSize) {
			this.windowDefaultSize = windowDefaultSize;
		}

		public int getMinSize() {
			return this.minWindowSize;
		}

		public void setMinSize(int minWindowSize) {
			this.minWindowSize = minWindowSize;
		}

		public double getDecisionThreshold() {
			return this.decisionThreshold;
		}

		public void setDecisionThreshold(double decisionThreshold) {
			this.decisionThreshold = decisionThreshold;
		}

		public boolean getRememberSizeFlag() {
			return this.rememberWindowSize;
		}

		public void setRememberSizeFlag(boolean flag) {
			this.rememberWindowSize = flag;
		}

		public int getResizingPolicy() {
			return this.windowResizePolicy;
		}

		public void setResizingPolicy(int value) {
			this.windowResizePolicy = value;
		}

		public boolean getDynamicWindowInOldClassifiersFlag() {
			return this.backgroundDynamicWindowsFlag;
		}

		public void getDynamicWindowInOldClassifiersFlag(boolean flag) {
			this.backgroundDynamicWindowsFlag = flag;
		}

	}

}
