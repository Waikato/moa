/*
 *    MahalanobisDistanceSingleMatrix.java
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
import com.yahoo.labs.samoa.instances.InstanceImpl;
import com.yahoo.labs.samoa.instances.Instances;
import com.yahoo.labs.samoa.instances.WekaToSamoaInstanceConverter;
import java.io.BufferedReader;
import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.IOException;
import org.apache.commons.math3.linear.Array2DRowRealMatrix;
import org.apache.commons.math3.linear.LUDecomposition;
import org.apache.commons.math3.linear.RealMatrix;
import weka.core.converters.ArffLoader.ArffReader;

/**
 * Global single-matrix Mahalanobis distance strategy pre-computed from
 * reference ARFF datasets.
 *
 * <p>Adapted from earlier Weka/MOA Mahalanobis distance helpers by Juan
 * Francisco Quesada-Brizuela and Milan Gajduk, refactored for allocation-free
 * squared-distance evaluation in {@link GroCH} and {@link moa.clusterers.gng.GNG}.</p>
 *
 * @author Andres L. Suarez-Cetrulo
 * @version $Revision: 1 $
 */
public class MahalanobisDistanceSingleMatrix implements ConceptDistance {

    private static final long serialVersionUID = 1L;

    public RealMatrix covarMatrix;

    private Integer[] attributeSubset;
    private Instances subsetHeaders;
    private Attribute[] subsetAttributes;
    Instance auxInst;
    private double[][] invCovar;
    private double[][] invCovarT;
    private double cachedDet;
    private double cachedDetFactor;
    private int dim;

    public MahalanobisDistanceSingleMatrix(String[] matrixDatasetsPath) {
        if (matrixDatasetsPath != null && matrixDatasetsPath.length > 0 && !"-1".equals(matrixDatasetsPath[0].trim())) {
            Instances[] datasets = new Instances[matrixDatasetsPath.length];
            for (int i = 0; i < datasets.length; i++) {
                datasets[i] = loadDataset(matrixDatasetsPath[i]);
            }
            Instances mergedDataset = (Instances) datasets[0].get(0).copy().dataset();
            for (int i = 0; i < datasets.length; i++) {
                for (int j = 0; j < datasets[i].numInstances(); j++) {
                    mergedDataset.add(datasets[i].get(j));
                }
            }
            this.covarMatrix = new Array2DRowRealMatrix(computePopulationCovariance(getFeaturesAsMatrix(mergedDataset)));
            initPrecomputedMatrix();
        }
    }

    public MahalanobisDistanceSingleMatrix(String[] matrixDatasetsPath, Integer[] topologyAttributeSubset) {
        this.attributeSubset = topologyAttributeSubset;
        if (matrixDatasetsPath != null && matrixDatasetsPath.length > 0 && !"-1".equals(matrixDatasetsPath[0].trim())) {
            Instances[] datasets = new Instances[matrixDatasetsPath.length];
            for (int i = 0; i < datasets.length; i++) {
                datasets[i] = loadDataset(matrixDatasetsPath[i]);
            }
            Instances mergedDataset = (Instances) datasets[0].get(0).copy().dataset();
            for (int i = 0; i < datasets.length; i++) {
                for (int j = 0; j < datasets[i].numInstances(); j++) {
                    mergedDataset.add(applyAttributeSubset(datasets[i].get(j)));
                }
            }
            mergedDataset.setAttributes(this.subsetAttributes);
            mergedDataset.setClassIndex(mergedDataset.get(0).numAttributes() - 1);

            this.covarMatrix = new Array2DRowRealMatrix(computePopulationCovariance(getFeaturesAsMatrix(mergedDataset)));
            initPrecomputedMatrix();
        }
    }

    private Instance applyAttributeSubset(Instance inst) {
        double classValueAux = inst.classValue();
        Instances subSetHeadersAux = new Instances(inst.dataset());
        int[] vPos = new int[this.attributeSubset.length + 1];
        Attribute[] vAtt = new Attribute[this.attributeSubset.length + 1];
        double[] vVal = new double[this.attributeSubset.length + 1];
        for (int j = 0; j <= this.attributeSubset.length; j++) {
            vPos[j] = j;
            if (j < this.attributeSubset.length) {
                int attrIdx = this.attributeSubset[j];
                if (attrIdx >= 0 && attrIdx < inst.classIndex()) {
                    vVal[j] = inst.value(attrIdx);
                    vAtt[j] = inst.attribute(attrIdx);
                } else {
                    throw new IllegalArgumentException(
                            "Invalid topology attribute index " + attrIdx + " (classIndex=" + inst.classIndex() + ")");
                }
            } else {
                vVal[j] = inst.classValue();
                vAtt[j] = inst.classAttribute();
            }
        }
        inst = new InstanceImpl(1, vVal, vPos, vPos.length);
        this.auxInst = inst.copy();

        if (this.subsetHeaders == null) {
            this.subsetHeaders = subSetHeadersAux;
            this.subsetHeaders.setAttributes(vAtt);
            this.subsetHeaders.setClassIndex(vAtt.length - 1);
            this.subsetAttributes = vAtt;
        }
        inst.setDataset(this.subsetHeaders);
        inst.setClassValue(inst.numAttributes() - 1, classValueAux);
        return inst;
    }

    public double[][] getFeaturesAsMatrix(Instances a) {
        double[][] res = new double[a.numInstances()][a.numAttributes()];
        for (int i = 0; i < res.length; ++i) {
            Instance ii = a.instance(i);
            for (int k = 0; k < res[i].length; ++k) {
                res[i][k] = ii.value(k);
            }
        }
        return res;
    }

    protected Instances loadDataset(String pathToArff) {
        WekaToSamoaInstanceConverter conv = new WekaToSamoaInstanceConverter();
        Instances data = null;
        try (BufferedReader reader = new BufferedReader(new FileReader(pathToArff))) {
            ArffReader arff = new ArffReader(reader);
            weka.core.Instances staticDataset = arff.getData();
            staticDataset.setClassIndex(staticDataset.numAttributes() - 1);
            data = conv.samoaInstances(arff.getData());
        } catch (FileNotFoundException e) {
            throw new IllegalArgumentException("ARFF file not found: " + pathToArff, e);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read ARFF file: " + pathToArff, e);
        }
        return data;
    }

    /**
     * Computes the Mahalanobis distance between two instances for an explicit
     * covariance matrix.
     *
     * @param v1 first vector
     * @param v2 second vector
     * @param m1 positive-definite covariance matrix
     * @return Mahalanobis distance
     */
    public double distance(Instance v1, Instance v2, RealMatrix m1) {
        double det = Math.pow((new LUDecomposition(m1).getDeterminant()), 1 / (v1.numAttributes()));
        double[] tempSub = new double[v1.numAttributes()];
        for (int i = 0; i < v1.numAttributes(); i++) {
            tempSub[i] = (v1.value(i) - v2.value(i));
        }
        double[] temp = new double[v1.numAttributes()];
        for (int i = 0; i < temp.length; i++) {
            temp[i] = tempSub[i] * det;
        }
        RealMatrix m2 = new Array2DRowRealMatrix(new double[][] { temp });
        RealMatrix m3 = m2.multiply(new LUDecomposition(m1).getSolver().getInverse());
        RealMatrix m4 = m3.multiply((new Array2DRowRealMatrix(new double[][] { temp })).transpose());
        return Math.sqrt(m4.getEntry(0, 0));
    }

    public Instance getAuxInstance() {
        return this.auxInst;
    }

    public Instance setAuxInstance(Instance inst) {
        this.auxInst = inst.copy();
        return this.auxInst;
    }

    /**
     * Computes population covariance (1/N) in fixed IEEE-754 operation order.
     */
    static double[][] computePopulationCovariance(double[][] matrix) {
        final int n = matrix.length;
        final int d = matrix[0].length;
        final double[] mean = new double[d];
        for (int c = 0; c < d; c++) {
            double avg = 0.0;
            for (int r = 0; r < n; r++) {
                avg += matrix[r][c];
            }
            mean[c] = avg / n;
        }
        final double[][] centered = new double[n][d];
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < d; c++) {
                centered[r][c] = matrix[r][c] - mean[c];
            }
        }
        final double[][] cov = new double[d][d];
        final double invN = 1.0 / n;
        for (int i = 0; i < d; i++) {
            for (int j = 0; j < d; j++) {
                double sum = 0.0;
                for (int r = 0; r < n; r++) {
                    sum += centered[r][i] * centered[r][j];
                }
                cov[i][j] = sum * invN;
            }
        }
        return cov;
    }

    private void initPrecomputedMatrix() {
        if (this.covarMatrix != null) {
            LUDecomposition lu = new LUDecomposition(this.covarMatrix);
            this.cachedDet = lu.getDeterminant();
            this.invCovar = lu.getSolver().getInverse().getData();
            this.dim = this.covarMatrix.getRowDimension();
            this.cachedDetFactor = Math.pow(this.cachedDet, 1 / this.dim);
            this.invCovarT = new double[this.dim][this.dim];
            for (int r = 0; r < this.dim; r++) {
                for (int c = 0; c < this.dim; c++) {
                    this.invCovarT[c][r] = this.invCovar[r][c];
                }
            }
        }
    }

    public double distance(double[] v1, double[] v2) {
        return distance(v1, v2, new double[v1.length]);
    }

    public double distanceSquared(double[] v1, double[] v2, double[] scratch) {
        final int d = v1.length;
        final double df = (d == this.dim) ? this.cachedDetFactor : Math.pow(this.cachedDet, 1 / d);
        if (df == 1.0) {
            for (int i = 0; i < d; i++) {
                scratch[i] = v1[i] - v2[i];
            }
        } else {
            for (int i = 0; i < d; i++) {
                scratch[i] = (v1[i] - v2[i]) * df;
            }
        }
        final double[][] invT = this.invCovarT;
        double sum = 0.0;
        for (int c = 0; c < d; c++) {
            final double[] col = invT[c];
            double acc = 0.0;
            for (int r = 0; r < d; r++) {
                acc += scratch[r] * col[r];
            }
            sum += acc * scratch[c];
        }
        return sum;
    }

    public double distance(double[] v1, double[] v2, double[] scratch) {
        return Math.sqrt(distanceSquared(v1, v2, scratch));
    }

    public double distance(Instance v1, Instance v2) {
        final int d = v1.numAttributes();
        final double df = (d == this.dim) ? this.cachedDetFactor : Math.pow(this.cachedDet, 1 / d);
        final double[][] invT = this.invCovarT;
        double[] temp = new double[d];
        if (df == 1.0) {
            for (int i = 0; i < d; i++) {
                temp[i] = v1.value(i) - v2.value(i);
            }
        } else {
            for (int i = 0; i < d; i++) {
                temp[i] = (v1.value(i) - v2.value(i)) * df;
            }
        }
        double sum = 0.0;
        for (int c = 0; c < d; c++) {
            final double[] col = invT[c];
            double acc = 0.0;
            for (int r = 0; r < d; r++) {
                acc += temp[r] * col[r];
            }
            sum += acc * temp[c];
        }
        return Math.sqrt(sum);
    }

    @Override
    public double distance(Instances a, Instances b) {
        return distance(getFeaturesAsMatrix(a), getFeaturesAsMatrix(b));
    }

    @Override
    public double[][] prepareQuery(Instances query) {
        return getFeaturesAsMatrix(query);
    }

    @Override
    public double distance(Instances query, double[][] queryMatrix, Instances target, double[][] targetWeights) {
        if (queryMatrix != null && targetWeights != null) {
            return distance(queryMatrix, targetWeights);
        }
        return distance(query, target);
    }

    public double distance(double[][] aData, double[][] bData) {
        final int m = aData.length;
        final int n = bData.length;
        if (m == 0 || n == 0) {
            return Double.NaN;
        }
        final int d = aData[0].length;
        final double[] scratch = new double[d];
        double totalDist = 0.0;
        for (int i = 0; i < m; i++) {
            final double[] ai = aData[i];
            double minDistSq = Double.MAX_VALUE;
            for (int j = 0; j < n; j++) {
                double distSq = distanceSquared(ai, bData[j], scratch);
                if (j == 0 || distSq < minDistSq) {
                    minDistSq = distSq;
                }
            }
            totalDist += Math.sqrt(minDistSq);
        }
        return totalDist / m;
    }
}
