/*
 *    BasicRegressionPerformanceEvaluator.java
 *    Copyright (C) 2011 University of Waikato, Hamilton, New Zealand
 *    @author Albert Bifet (abifet at cs dot waikato dot ac dot nz)
 *
 *    This program is free software; you can redistribute it and/or modify
 *    it under the terms of the GNU General Public License as published by
 *    the Free Software Foundation; either version 3 of the License, or
 *    (at your option) any later version.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU General Public License for more details.
 *
 *    You should have received a copy of the GNU General Public License
 *    along with this program. If not, see <http://www.gnu.org/licenses/>.
 *
 */
package moa.evaluation;

import moa.AbstractMOAObject;
import java.util.ArrayList;
import java.util.Arrays;
import moa.core.Example;
import moa.core.Measurement;

import com.yahoo.labs.samoa.instances.Instance;
import com.yahoo.labs.samoa.instances.Prediction;

/**
 * Regression evaluator that performs basic incremental evaluation.
 *
 * @author Albert Bifet (abifet at cs dot waikato dot ac dot nz)
 * @version $Revision: 7 $
 */
public class BasicRegressionPerformanceEvaluator extends AbstractMOAObject
        implements RegressionPerformanceEvaluator {

    private static final long serialVersionUID = 1L;

    /** Value predicted when the learner abstains (NaN or no vote). NaN keeps the NaN. */
    protected double fillAbstain = 0.0;

    public void setFillAbstain(double constant) {
        this.fillAbstain = constant;
    }

    public double getFillAbstain() {
        return this.fillAbstain;
    }

    protected boolean countAbstentions = false;

    /** Turns the abstention count on or off. It is off by default. */
    public void setCountAbstentions(boolean count) {
        this.countAbstentions = count;
    }

    protected double abstentions;

    protected double weightObserved;

    protected double squareError;

    protected double averageError;

    protected double sumTarget;

    protected double squareTargetError;

    protected double averageTargetError;

    protected double totalSumSquares;

    protected double numAttributes;

    @Override
    public void reset() {
        this.weightObserved = 0.0;
        this.abstentions = 0.0;
        this.squareError = 0.0;
        this.averageError = 0.0;
        this.sumTarget = 0.0;
        this.averageTargetError = 0.0;
        this.squareTargetError = 0.0;
        this.totalSumSquares = 0.0;
        this.numAttributes = 0.0;
    }

    @Override
    public void addResult(Example<Instance> example, double[] prediction) {
        Instance inst = example.getData();
        if (inst.weight() > 0.0) {
            double predicted = prediction.length > 0 ? prediction[0] : Double.NaN;
            if (Double.isNaN(predicted)) {
                if (this.countAbstentions) {
                    this.abstentions += inst.weight();
                }
                predicted = this.fillAbstain;
            }
            double meanTarget = this.weightObserved != 0 ?
                this.sumTarget / this.weightObserved : inst.classValue();
            this.squareError += (inst.classValue() - predicted) * (inst.classValue() - predicted);
            this.averageError += Math.abs(inst.classValue() - predicted);
            this.squareTargetError += (inst.classValue() - meanTarget) * (inst.classValue() - meanTarget);
            this.averageTargetError += Math.abs(inst.classValue() - meanTarget);
            this.sumTarget += inst.classValue();
            this.weightObserved += inst.weight();
            this.numAttributes = inst.numAttributes();
        }
    }

    @Override
    public Measurement[] getPerformanceMeasurements() {
        ArrayList<Measurement> measurements = new ArrayList<Measurement>(Arrays.asList(
                new Measurement("classified instances",
                        getTotalWeightObserved()),
                new Measurement("mean absolute error",
                        getMeanError()),
                new Measurement("root mean squared error",
                        getSquareError()),
                new Measurement("relative mean absolute error",
                        getRelativeMeanError()),
                new Measurement("relative root mean squared error",
                        getRelativeSquareError()),
                new Measurement("coefficient of determination",
                        getCoefficientOfDetermination()),
                new Measurement("adjusted coefficient of determination",
                        getAdjustedCoefficientOfDetermination())
        ));
        if (this.countAbstentions) {
            measurements.add(new Measurement("abstentions", getAbstentions()));
        }
        return measurements.toArray(new Measurement[0]);
    }

    /** Total weight of abstentions (NaN or no vote). */
    public double getAbstentions() {
        return this.abstentions;
    }

    public double getTotalWeightObserved() {
        return this.weightObserved;
    }

    public double getCoefficientOfDetermination() {
        if(weightObserved > 0.0) {
            double SSres = squareError;
            double SStot = squareTargetError;

            return 1 - (SSres / SStot);
        }
        return 0.0;
    }

    public double getAdjustedCoefficientOfDetermination() {
        return 1 - ((1-getCoefficientOfDetermination())*(getTotalWeightObserved() - 1)) /
                (getTotalWeightObserved() - numAttributes - 1);
    }

    public double getMeanError() {
        return this.weightObserved > 0.0 ? this.averageError
                / this.weightObserved : 0.0;
    }

    public double getSquareError() {
        return Math.sqrt(this.weightObserved > 0.0 ? this.squareError
                / this.weightObserved : 0.0);
    }

    public double getTargetMeanError() {
        return this.weightObserved > 0.0 ? this.averageTargetError
                / this.weightObserved : 0.0;
    }

    public double getTargetSquareError() {
        return Math.sqrt(this.weightObserved > 0.0 ? this.squareTargetError
                / this.weightObserved : 0.0);
    }

    @Override
    public void getDescription(StringBuilder sb, int indent) {
        Measurement.getMeasurementsDescription(getPerformanceMeasurements(),
                sb, indent);
    }

    private double getRelativeMeanError() {
        //double targetMeanError = getTargetMeanError();
        //return targetMeanError > 0 ? getMeanError()/targetMeanError : 0.0;
        return this.averageTargetError> 0 ?
                this.averageError/this.averageTargetError : 0.0;
    }

    private double getRelativeSquareError() {
        //double targetSquareError = getTargetSquareError();
        //return targetSquareError > 0 ? getSquareError()/targetSquareError : 0.0;
        return Math.sqrt(this.squareTargetError> 0 ?
                this.squareError/this.squareTargetError : 0.0);
    }

    @Override
    public void addResult(Example<Instance> example, Prediction prediction) {
        addResult(example, prediction != null ? prediction.getVotes(0) : new double[0]);
    }
}
