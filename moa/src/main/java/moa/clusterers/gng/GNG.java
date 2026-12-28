/*
 *    GNG.java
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

import com.github.javacliparser.FlagOption;
import com.github.javacliparser.FloatOption;
import com.github.javacliparser.IntOption;
import com.yahoo.labs.samoa.instances.Instance;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedList;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import moa.classifiers.meta.MahalanobisDistanceSingleMatrix;
import moa.cluster.Clustering;
import moa.cluster.SphereCluster;
import moa.clusterers.AbstractClusterer;
import moa.core.Measurement;
import moa.core.StringUtils;

/**
 * Growing Neural Gas (GNG) incremental topology-preserving clusterer.
 *
 * <p>Implements Bernd Fritzke's (1995) Growing Neural Gas algorithm with
 * undirected edge aging and pruning, supporting Euclidean and pre-inverted
 * Mahalanobis distances.</p>
 *
 * <p>Reference:<br>
 * Bernd Fritzke. A Growing Neural Gas Network Learns Topologies.
 * Advances in Neural Information Processing Systems 7 (NIPS 1994), pp. 625-632, 1995.</p>
 *
 * <p>Parameters:</p>
 * <ul>
 * <li>-l : Lambda, number of steps between new unit insertions.</li>
 * <li>-m : Maximum edge age before pruning.</li>
 * <li>-a : Error reduction factor {@code alpha} on unit insertion.</li>
 * <li>-d : Global error decay factor per step.</li>
 * <li>-e : Winner learning rate {@code epsilon_b}.</li>
 * <li>-n : Neighbor learning rate {@code epsilon_n}.</li>
 * <li>-c : Maximum number of prototypes to create.</li>
 * <li>-N : Maximum number of active units in the graph (continues adapting existing units when reached).</li>
 * <li>-b : Include class attribute as a feature in the topology.</li>
 * </ul>
 *
 * @author Andres L. Suarez-Cetrulo
 * @version $Revision: 2 $
 */
public class GNG extends AbstractClusterer implements Cloneable {

    private static final long serialVersionUID = -8566293434212159290L;
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1);

    public int id;
    private ArrayList<GUnit> S;
    private ArrayList<double[]> receivedPatterns;

    public IntOption lambdaOption = new IntOption("lambda", 'l', "Lambda", 100);
    public IntOption maxAgeOption = new IntOption("maxAge", 'm', "MaximumAge", 200);
    public FloatOption alfaOption = new FloatOption("alfa", 'a', "Alfa", 0.5);
    public FloatOption constantOption = new FloatOption("d", 'd', "d", 0.995);
    public FloatOption BepsilonOption = new FloatOption("epsilonB", 'e', "EpsilonB", 0.2);
    public FloatOption NepsilonOption = new FloatOption("epsilonN", 'n', "EpsilonN", 0.006);
    public IntOption stoppingCriteriaOption = new IntOption("stoppingCriteria", 'c', "Fixed Stopping criteria", 100);
    public IntOption maxNodesOption = new IntOption("maxNodes", 'N',
            "Maximum number of active GNG units (continues adapting existing units when reached).",
            Integer.MAX_VALUE, 2, Integer.MAX_VALUE);
    public FlagOption classAsAttributeOption = new FlagOption("classAsFeature", 'b',
            "Should the class be considered as a feature in the topology?");

    public IntOption percentualStoppingCriteriaOption = new IntOption("percentualStoppingCriteria", 'p',
            "Stopping criteria as a compression rate of examples seen (-1 to disable it).", -1, -1, 100);
    public FloatOption quantizationErrAsStoppingCriteriaOption = new FloatOption("quantizationErrAsStoppingCriteria", 'q',
            "The stopping criteria is the quantization error specified (-1 to disable it).", -1.0);
    public FloatOption quantizationErrDeltaAsStoppingCriteriaOption = new FloatOption("quantizationErrDeltaAsStoppingCriteria", 't',
            "The algorithm will stop training when the quantization error does not change more than this threshold (Integer.MIN_VALUE to disable it). "
            + "Add a negative number for only allowing the error to decrease", Integer.MIN_VALUE);
    public IntOption movingAverageSizeForDeltaStoppingOption = new IntOption("movingAverageSizeForDeltaStopping", 's',
            "Length of the moving average to track changes in the quantization error when using delta as a stopping criteria.", 10);

    private long instancesSeen;
    private int neuronsCreated;

    public MahalanobisDistanceSingleMatrix distObj;
    public boolean useMahalanobisDistances;
    public Instance auxInst;
    private double lastNearestDist;
    private double[] distScratch;
    private boolean keepReceivedPatterns = true;

    public GNG() {
        this.id = NEXT_ID.getAndIncrement();
    }

    @Override
    public String getPurposeString() {
        return "Growing Neural Gas (Fritzke, 1995) incremental topology-preserving clusterer.";
    }

    public void setKeepReceivedPatterns(boolean keep) {
        this.keepReceivedPatterns = keep;
    }

    public boolean getKeepReceivedPatterns() {
        return this.keepReceivedPatterns;
    }

    public double[][] getPrototypeWeights() {
        if (this.S == null) {
            return new double[0][];
        }
        double[][] weights = new double[this.S.size()][];
        for (int i = 0; i < weights.length; i++) {
            weights[i] = this.S.get(i).w;
        }
        return weights;
    }

    public ArrayList<GUnit> getS() {
        return this.S;
    }

    @Override
    public void resetLearningImpl() {
        this.S = new ArrayList<GUnit>();
        this.instancesSeen = 0;
        this.neuronsCreated = 0;
        this.receivedPatterns = new ArrayList<double[]>();

        if (this.percentualStoppingCriteriaOption.getValue() != -1
                || this.quantizationErrAsStoppingCriteriaOption.getValue() != -1.0) {
            this.stoppingCriteriaOption.setValue(Integer.MAX_VALUE);
        }
    }

    @Override
    public void resetLearning() {
        resetLearningImpl();
    }

    public int getNumberOfPrototypesCreated() {
        return this.neuronsCreated;
    }

    /**
     * Returns the quantization error across stored patterns.
     */
    public double getQuantizationError() {
        if (this.S == null || this.S.isEmpty() || this.receivedPatterns == null || this.receivedPatterns.isEmpty()) {
            return 0.0;
        }
        double sumErrors = 0.0;
        for (int i = 0; i < this.receivedPatterns.size(); i++) {
            double[] currentPattern = this.receivedPatterns.get(i);
            sumErrors += distance(currentPattern, getNearest(currentPattern)[0].w);
        }
        return sumErrors / (double) this.S.size();
    }

    /**
     * Multi-pass training over buffered patterns until the configured stopping
     * criterion is satisfied.
     */
    public void trainUntilFulfilled() {
        if (this.receivedPatterns == null || this.receivedPatterns.isEmpty()) {
            return;
        }

        double targetDelta = this.quantizationErrDeltaAsStoppingCriteriaOption.getValue();
        double targetError = this.quantizationErrAsStoppingCriteriaOption.getValue();

        if (targetDelta != Integer.MIN_VALUE) {
            MovingAverage ma = new MovingAverage(this.movingAverageSizeForDeltaStoppingOption.getValue());
            ma.add(new BigDecimal(getQuantizationError(), MathContext.DECIMAL64));

            double qe = 0.0;
            for (int j = 0, counter = 0;
                    ((qe - ma.getAverage().doubleValue()) / ma.getAverage().doubleValue()) < targetDelta
                    || counter < this.movingAverageSizeForDeltaStoppingOption.getValue();
                    j++, counter++) {
                trainOnInstanceImpl(this.receivedPatterns.get(j));
                qe = getQuantizationError();
                ma.add(new BigDecimal(qe, MathContext.DECIMAL64));
                if (j + 1 == this.receivedPatterns.size()) {
                    j = -1;
                }
            }
        } else if (targetError != -1.0) {
            for (int j = 0; getQuantizationError() < targetError; j++) {
                trainOnInstanceImpl(this.receivedPatterns.get(j));
                if (j + 1 == this.receivedPatterns.size()) {
                    j = -1;
                }
            }
        } else {
            double perc = this.percentualStoppingCriteriaOption.getValue();
            int maxPrototypes;
            if (perc != -1) {
                maxPrototypes = (int) (((double) perc / 100.0) * this.receivedPatterns.size());
            } else {
                maxPrototypes = this.stoppingCriteriaOption.getValue();
            }
            this.stoppingCriteriaOption.setValue(maxPrototypes);

            for (int j = 0; getNumberOfPrototypesCreated() < maxPrototypes; j++) {
                trainOnInstanceImpl(this.receivedPatterns.get(j));
                if (j + 1 == this.receivedPatterns.size()) {
                    j = -1;
                }
            }
        }
    }

    private static boolean isFinitePattern(double[] pattern) {
        if (pattern == null || pattern.length == 0) {
            return false;
        }
        for (int i = 0; i < pattern.length; i++) {
            if (!Double.isFinite(pattern[i])) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void trainOnInstance(Instance inst) {
        trainOnInstanceImpl(inst);
    }

    @Override
    public void trainOnInstanceImpl(Instance inst) {
        if (inst == null) {
            return;
        }
        if (this.S == null) {
            resetLearningImpl();
        }
        trainOnInstanceImpl(parseInstanceToArray(inst));
    }

    private void trainOnInstanceImpl(double[] pattern) {
        if (!isFinitePattern(pattern)) {
            return;
        }
        if (this.S == null) {
            resetLearningImpl();
        }
        this.instancesSeen++;

        if (this.keepReceivedPatterns) {
            this.receivedPatterns.add(pattern);
        }

        if (GUnit.getNumberOfGPrototypes(this.S) < 2) {
            if (this.S.isEmpty() || !Arrays.equals(this.S.get(0).w, pattern)) {
                this.S.add(new GUnit(pattern, 0));
            }
        } else if (this.neuronsCreated < this.stoppingCriteriaOption.getValue()) {
            GUnit[] best = getNearest(pattern);
            GUnit s1 = best[0];
            GUnit s2 = best[1];

            s1.updateAges();
            s1.setError(s1.getError() + this.lastNearestDist);

            s1.updateW(this.BepsilonOption.getValue(), pattern);
            final double nepsilon = this.NepsilonOption.getValue();
            final int nSize = s1.neighbors.size();
            for (int j = 0; j < nSize; j++) {
                GEdge edge = s1.neighbors.get(j);
                GUnit nb = (edge.p0 != s1) ? edge.p0 : edge.p1;
                nb.updateW(nepsilon, pattern);
            }

            GEdge c = s1.searchEdge(s2);
            if (c == null) {
                s1.addNeighbor(s2);
            } else {
                c.age = 0;
            }

            if (s1.purgueGEdgesAndCheck(this.maxAgeOption.getValue())) {
                for (int k = 0; k < this.S.size(); k++) {
                    if (this.S.get(k).neighbors.size() == 0) {
                        this.S.remove(k);
                        --k;
                    }
                }
            }

            if (this.instancesSeen % this.lambdaOption.getValue() == 0
                    && this.instancesSeen > 0
                    && this.S.size() < this.maxNodesOption.getValue()) {
                GUnit q = computeQ();
                if (q != null && q.neighbors != null && !q.neighbors.isEmpty()) {
                    GUnit f = computeneighborWithGreatestError(q);
                    GUnit r = interpolate(q, f);

                    double aux = q.getError();
                    aux *= this.alfaOption.getValue();
                    q.setError(aux);
                    aux = f.getError();
                    aux *= this.alfaOption.getValue();
                    f.setError(aux);

                    r.setError(q.getError());
                    this.S.add(r);
                    this.neuronsCreated++;
                }
            }

            for (int i = 0; i < this.S.size(); i++) {
                GUnit current = this.S.get(i);
                double error = current.getError();
                error *= this.constantOption.getValue();
                current.setError(error);
            }
        }
    }

    public GUnit interpolate(GUnit q, GUnit f) {
        double[] wr = new double[q.w.length];
        for (int i = 0; i < wr.length; i++) {
            wr[i] = 0.5 * (q.w[i] + f.w[i]);
        }
        GUnit r = new GUnit(wr, 0);
        r.addNeighbor(q);
        r.addNeighbor(f);
        q.removeNeighbor(f);
        return r;
    }

    public GUnit computeneighborWithGreatestError(GUnit q) {
        GUnit f;
        double error;
        double greatest = -1.0;
        int posGreatestErrorneighbor = 0;

        for (int i = 0; i < q.neighbors.size(); i++) {
            GEdge current = q.neighbors.get(i);
            if (current.p0 == q) {
                error = current.p1.getError();
            } else {
                error = current.p0.getError();
            }
            if (error > greatest) {
                greatest = error;
                posGreatestErrorneighbor = i;
            }
        }

        if (q.neighbors.get(posGreatestErrorneighbor).p0 == q) {
            f = q.neighbors.get(posGreatestErrorneighbor).p1;
        } else {
            f = q.neighbors.get(posGreatestErrorneighbor).p0;
        }
        return f;
    }

    /**
     * Returns the unit with the highest accumulated error.
     */
    public GUnit computeQ() {
        double greatest = -1.0;
        int posGreatest = 0;
        for (int i = 0; i < this.S.size(); i++) {
            GUnit current = this.S.get(i);
            double error = current.getError();
            if (error > greatest) {
                greatest = error;
                posGreatest = i;
            }
        }
        return this.S.get(posGreatest);
    }

    public GUnit[] getNearest(double[] pattern) {
        GUnit first;
        GUnit second;
        GUnit[] p = new GUnit[2];

        if (this.S.size() >= 2) {
            double d0 = distanceSquared(this.S.get(0).w, pattern);
            double d1 = distanceSquared(this.S.get(1).w, pattern);
            double firstDistSq;
            double secondDistSq;
            if (d0 <= d1) {
                first = this.S.get(0);
                firstDistSq = d0;
                second = this.S.get(1);
                secondDistSq = d1;
            } else {
                first = this.S.get(1);
                firstDistSq = d1;
                second = this.S.get(0);
                secondDistSq = d0;
            }

            final int size = this.S.size();
            for (int j = 2; j < size; j++) {
                GUnit candidate = this.S.get(j);
                double dSq = distanceSquared(candidate.w, pattern);
                if (dSq < firstDistSq) {
                    second = first;
                    secondDistSq = firstDistSq;
                    first = candidate;
                    firstDistSq = dSq;
                } else if (dSq < secondDistSq) {
                    second = candidate;
                    secondDistSq = dSq;
                }
            }
            this.lastNearestDist = Math.sqrt(firstDistSq);
            p[0] = first;
            p[1] = second;
        } else if (this.S.size() > 0) {
            p[0] = this.S.get(0);
            p[1] = this.S.get(0);
            this.lastNearestDist = distance(p[0].w, pattern);
        } else {
            return null;
        }
        return p;
    }

    private double distanceSquared(double[] w1, double[] w2) {
        if (this.useMahalanobisDistances) {
            if (this.distScratch == null || this.distScratch.length < w1.length) {
                this.distScratch = new double[w1.length];
            }
            return this.distObj.distanceSquared(w1, w2, this.distScratch);
        }
        return GUnit.distSquared(w1, w2);
    }

    public double distance(double[] w1, double[] w2) {
        if (this.useMahalanobisDistances) {
            if (this.distScratch == null || this.distScratch.length < w1.length) {
                this.distScratch = new double[w1.length];
            }
            return this.distObj.distance(w1, w2, this.distScratch);
        }
        return GUnit.dist(w1, w2);
    }

    public void setMahalanobisDistObj(MahalanobisDistanceSingleMatrix mDist) {
        this.distObj = mDist;
        this.useMahalanobisDistances = true;
    }

    public void setAuxInstance(Instance inst) {
        this.auxInst = inst;
    }

    public double[] parseInstanceToArray(Instance inst) {
        double[] pattern = new double[inst.numValues() - (this.classAsAttributeOption.isSet() ? 0 : 1)];
        for (int i = 0; i < pattern.length; i++) {
            pattern[i] = inst.value(i);
        }
        return pattern;
    }

    @Override
    public void getModelDescription(StringBuilder out, int indent) {
        int activeUnits = (this.S != null) ? this.S.size() : 0;
        StringUtils.appendIndented(out, indent,
                "Growing Neural Gas: " + activeUnits + " active units, "
                + this.neuronsCreated + " prototypes created, "
                + this.instancesSeen + " instances seen.");
        StringUtils.appendNewline(out);
    }

    @Override
    public boolean isRandomizable() {
        return false;
    }

    @Override
    public Clustering getClusteringResult() {
        Clustering clustering = new Clustering();
        if (this.S == null || this.S.isEmpty()) {
            return clustering;
        }
        for (GUnit unit : this.S) {
            if (unit.w == null || unit.w.length == 0) {
                continue;
            }
            double radius = 0.0;
            if (unit.neighbors != null && !unit.neighbors.isEmpty()) {
                double sumDist = 0.0;
                int count = 0;
                for (GEdge edge : unit.neighbors) {
                    GUnit other = (edge.p0 != unit) ? edge.p0 : edge.p1;
                    if (other != null && other.w != null && other.w.length == unit.w.length) {
                        sumDist += GUnit.dist(unit.w, other.w);
                        count++;
                    }
                }
                if (count > 0) {
                    radius = 0.5 * (sumDist / count);
                }
            }
            clustering.add(new SphereCluster(unit.w.clone(), radius, 1.0));
        }
        return clustering;
    }

    @Override
    public double[] getVotesForInstance(Instance inst) {
        if (this.S == null || this.S.isEmpty() || inst == null) {
            return new double[0];
        }
        double[] votes = new double[this.S.size()];
        double[] pattern = parseInstanceToArray(inst);
        if (!isFinitePattern(pattern)) {
            votes[0] = 1.0;
            return votes;
        }
        int bestIdx = 0;
        double bestDistSq = Double.MAX_VALUE;
        for (int i = 0; i < this.S.size(); i++) {
            GUnit u = this.S.get(i);
            if (u.w != null && u.w.length == pattern.length) {
                double dSq = distanceSquared(u.w, pattern);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    bestIdx = i;
                }
            }
        }
        votes[bestIdx] = 1.0;
        return votes;
    }

    @Override
    protected Measurement[] getModelMeasurementsImpl() {
        return new Measurement[] {
            new Measurement("active units", this.S != null ? this.S.size() : 0),
            new Measurement("prototypes created", this.neuronsCreated),
            new Measurement("instances seen", this.instancesSeen)
        };
    }

    public long getInstancesSeen() {
        return this.instancesSeen;
    }

    public int getReceivedPatternsCount() {
        return (this.receivedPatterns != null) ? this.receivedPatterns.size() : 0;
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        out.defaultWriteObject();
        int numUnits = (this.S != null) ? this.S.size() : 0;
        out.writeInt(numUnits);
        if (numUnits == 0) {
            return;
        }
        IdentityHashMap<GUnit, Integer> unitToIdx = new IdentityHashMap<GUnit, Integer>(numUnits * 2);
        for (int i = 0; i < numUnits; i++) {
            unitToIdx.put(this.S.get(i), i);
        }
        ArrayList<GEdge> edges = new ArrayList<GEdge>();
        IdentityHashMap<GEdge, Integer> edgeToIdx = new IdentityHashMap<GEdge, Integer>();
        int[][] unitNeighborIndices = new int[numUnits][];
        for (int i = 0; i < numUnits; i++) {
            GUnit u = this.S.get(i);
            ArrayList<GEdge> nbrs = u.neighbors;
            if (nbrs == null || nbrs.isEmpty()) {
                unitNeighborIndices[i] = new int[0];
                continue;
            }
            int[] idxs = new int[nbrs.size()];
            int validCount = 0;
            for (int j = 0; j < nbrs.size(); j++) {
                GEdge e = nbrs.get(j);
                Integer eIdx = edgeToIdx.get(e);
                if (eIdx == null) {
                    Integer p0Idx = unitToIdx.get(e.p0);
                    Integer p1Idx = unitToIdx.get(e.p1);
                    if (p0Idx == null || p1Idx == null) {
                        continue;
                    }
                    eIdx = edges.size();
                    edges.add(e);
                    edgeToIdx.put(e, eIdx);
                }
                idxs[validCount++] = eIdx;
            }
            unitNeighborIndices[i] = (validCount == idxs.length) ? idxs : Arrays.copyOf(idxs, validCount);
        }

        out.writeInt(edges.size());
        for (GEdge e : edges) {
            out.writeInt(unitToIdx.get(e.p0));
            out.writeInt(unitToIdx.get(e.p1));
            out.writeInt(e.age);
        }
        for (int i = 0; i < numUnits; i++) {
            int[] idxs = unitNeighborIndices[i];
            out.writeInt(idxs.length);
            for (int eIdx : idxs) {
                out.writeInt(eIdx);
            }
        }
    }

    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        int numUnits = in.readInt();
        if (this.S != null) {
            for (GUnit u : this.S) {
                u.neighbors = new ArrayList<GEdge>();
            }
        }
        if (numUnits == 0 || this.S == null) {
            return;
        }
        int numEdges = in.readInt();
        GEdge[] edges = new GEdge[numEdges];
        for (int i = 0; i < numEdges; i++) {
            int p0Idx = in.readInt();
            int p1Idx = in.readInt();
            int age = in.readInt();
            edges[i] = new GEdge(this.S.get(p0Idx), this.S.get(p1Idx), age);
        }
        for (int i = 0; i < numUnits; i++) {
            int deg = in.readInt();
            ArrayList<GEdge> nbrs = new ArrayList<GEdge>(deg);
            for (int j = 0; j < deg; j++) {
                nbrs.add(edges[in.readInt()]);
            }
            this.S.get(i).neighbors = nbrs;
        }
    }

    @Override
    public GNG clone() {
        try {
            GNG cloned = (GNG) super.clone();
            cloned.id = NEXT_ID.getAndIncrement();

            if (this.S != null) {
                IdentityHashMap<GUnit, GUnit> unitMap = new IdentityHashMap<GUnit, GUnit>();
                ArrayList<GUnit> newS = new ArrayList<GUnit>(this.S.size());
                for (GUnit u : this.S) {
                    GUnit newU = new GUnit(u);
                    unitMap.put(u, newU);
                    newS.add(newU);
                }

                IdentityHashMap<GEdge, GEdge> edgeMap = new IdentityHashMap<GEdge, GEdge>();
                for (GUnit oldU : this.S) {
                    if (oldU.neighbors != null) {
                        for (GEdge oldEdge : oldU.neighbors) {
                            if (!edgeMap.containsKey(oldEdge)) {
                                GUnit newP0 = unitMap.get(oldEdge.p0);
                                GUnit newP1 = unitMap.get(oldEdge.p1);
                                if (newP0 != null && newP1 != null) {
                                    GEdge newEdge = new GEdge(newP0, newP1, oldEdge.age);
                                    edgeMap.put(oldEdge, newEdge);
                                }
                            }
                        }
                    }
                }

                for (GUnit oldU : this.S) {
                    GUnit newU = unitMap.get(oldU);
                    if (oldU.neighbors != null && newU != null) {
                        for (GEdge oldEdge : oldU.neighbors) {
                            GEdge newEdge = edgeMap.get(oldEdge);
                            if (newEdge != null) {
                                newU.neighbors.add(newEdge);
                            }
                        }
                    }
                }
                cloned.S = newS;
            }

            if (this.receivedPatterns != null) {
                cloned.receivedPatterns = new ArrayList<double[]>(this.receivedPatterns.size());
                for (double[] pat : this.receivedPatterns) {
                    cloned.receivedPatterns.add(pat != null ? pat.clone() : null);
                }
            }

            if (this.auxInst != null) {
                cloned.auxInst = (Instance) this.auxInst.copy();
            }

            return cloned;
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }

    public static class MovingAverage implements Serializable {

        private static final long serialVersionUID = 1L;

        private final Queue<BigDecimal> window = new LinkedList<BigDecimal>();
        private final int period;
        private BigDecimal sum = BigDecimal.ZERO;

        public MovingAverage(int period) {
            if (period <= 0) {
                throw new IllegalArgumentException("Period must be a positive integer");
            }
            this.period = period;
        }

        public void add(BigDecimal num) {
            this.sum = this.sum.add(num);
            this.window.add(num);
            if (this.window.size() > this.period) {
                this.sum = this.sum.subtract(this.window.remove());
            }
        }

        public BigDecimal getAverage() {
            if (this.window.isEmpty()) {
                return BigDecimal.ZERO;
            }
            BigDecimal divisor = BigDecimal.valueOf(this.window.size());
            return this.sum.divide(divisor, 2, RoundingMode.HALF_UP);
        }
    }
}
