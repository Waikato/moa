/*
 *    GroCHChangeDetector.java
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
package moa.classifiers.core.driftdetection;

import moa.core.ObjectRepository;
import moa.options.ClassOption;
import moa.tasks.TaskMonitor;

/**
 * Adapter around MOA {@link ChangeDetector} implementations that tracks warning
 * onset edges and pairs an {@link ADWIN} warning sub-detector ({@code delta=0.01})
 * whenever the wrapped detector does not expose a warning zone (such as
 * {@link ADWINChangeDetector} or {@link PageHinkleyDM}).
 *
 * @author Andres L. Suarez-Cetrulo
 * @version $Revision: 1 $
 */
public class GroCHChangeDetector extends AbstractChangeDetector {

    private static final long serialVersionUID = 2461734596321887617L;
    private static final double DEFAULT_FALLBACK_WARNING_DELTA = 0.01;

    public ClassOption driftDetectionMethodOption = new ClassOption("driftDetectionMethod", 'x',
            "Change detector for drifts and its parameters", ChangeDetector.class, "ADDM -a 1.0E-5 -p 1.0E-4");

    private ChangeDetector driftDetectionMethod;
    private boolean nativeWarningZone;
    private ADWIN fallbackWarningAdwin;
    private boolean fallbackWarningZone;
    private boolean isWarningDetected;

    public GroCHChangeDetector() {
        setDriftDetector(((ChangeDetector) getPreparedClassOption(this.driftDetectionMethodOption)).copy());
    }

    public GroCHChangeDetector(ClassOption changeDetectorOption, ChangeDetector changeDetector) {
        this.driftDetectionMethodOption = changeDetectorOption;
        setDriftDetector(changeDetector);
    }

    private static boolean supportsNativeWarningZone(ChangeDetector detector) {
        if (detector == null) {
            return false;
        }
        if (detector instanceof GroCHChangeDetector) {
            return ((GroCHChangeDetector) detector).hasNativeWarningZone();
        }
        return (detector instanceof ADDM)
                || (detector instanceof DDM)
                || (detector instanceof EDDM)
                || (detector instanceof RDDM)
                || (detector instanceof HDDM_A_Test)
                || (detector instanceof HDDM_W_Test)
                || (detector instanceof EWMAChartDM)
                || (detector instanceof STEPD);
    }

    /**
     * Returns {@code true} when the primary detector natively implements a
     * warning zone (or is {@link ADDM}).
     */
    public boolean hasNativeWarningZone() {
        return this.nativeWarningZone;
    }

    /**
     * Returns {@code true} when warning signals come from a separate
     * point-change sub-detector rather than a continuous warning zone.
     */
    public boolean isDualDetector() {
        return (this.driftDetectionMethod instanceof ADDM) || !this.nativeWarningZone;
    }

    @Override
    public void input(double inputValue) {
        this.isWarningDetected = false;
        if (this.nativeWarningZone) {
            boolean wasWarningZone = this.driftDetectionMethod.getWarningZone();
            this.driftDetectionMethod.input(inputValue);
            if (this.driftDetectionMethod instanceof ADDM) {
                this.isWarningDetected = ((ADDM) this.driftDetectionMethod).getWarning();
            } else if (!wasWarningZone && this.driftDetectionMethod.getWarningZone()) {
                this.isWarningDetected = true;
            }
        } else {
            this.driftDetectionMethod.input(inputValue);
            if (this.fallbackWarningAdwin == null) {
                this.fallbackWarningAdwin = new ADWIN(DEFAULT_FALLBACK_WARNING_DELTA);
            }
            double prevEst = this.fallbackWarningAdwin.getEstimation();
            if (this.fallbackWarningAdwin.setInput(inputValue)
                    && this.fallbackWarningAdwin.getEstimation() > prevEst) {
                this.isWarningDetected = true;
                this.fallbackWarningZone = true;
            }
            if (this.driftDetectionMethod.getChange()) {
                this.fallbackWarningZone = false;
            }
        }
    }

    @Override
    public void resetLearning() {
        this.driftDetectionMethod.resetLearning();
        this.isWarningDetected = false;
        if (!this.nativeWarningZone) {
            this.fallbackWarningAdwin = new ADWIN(DEFAULT_FALLBACK_WARNING_DELTA);
            this.fallbackWarningZone = false;
        }
    }

    public void resetWarningDetector() {
        if (this.driftDetectionMethod instanceof ADDM) {
            ((ADDM) this.driftDetectionMethod).resetWarningDetector();
        } else if (!this.nativeWarningZone) {
            this.fallbackWarningAdwin = new ADWIN(DEFAULT_FALLBACK_WARNING_DELTA);
            this.fallbackWarningZone = false;
        }
    }

    public void resetDriftDetector() {
        if (this.driftDetectionMethod instanceof ADDM) {
            ((ADDM) this.driftDetectionMethod).resetDriftDetector();
        }
    }

    public void resetAfterDrift(ChangeDetector freshDetector) {
        if (this.driftDetectionMethod instanceof ADDM) {
            ((ADDM) this.driftDetectionMethod).resetDriftDetector();
        } else {
            setDriftDetector(freshDetector);
        }
    }

    public final void setDriftDetector(ChangeDetector changeDetector) {
        this.driftDetectionMethod = changeDetector;
        this.nativeWarningZone = supportsNativeWarningZone(changeDetector);
        this.isWarningDetected = false;
        if (!this.nativeWarningZone) {
            this.fallbackWarningAdwin = new ADWIN(DEFAULT_FALLBACK_WARNING_DELTA);
            this.fallbackWarningZone = false;
        } else {
            this.fallbackWarningAdwin = null;
            this.fallbackWarningZone = false;
        }
    }

    @Override
    public void getDescription(StringBuilder sb, int indent) {
        this.driftDetectionMethod.getDescription(sb, indent);
    }

    @Override
    protected void prepareForUseImpl(TaskMonitor monitor, ObjectRepository repository) {
        this.driftDetectionMethod.prepareForUse();
    }

    @Override
    public boolean getWarningZone() {
        return this.nativeWarningZone ? this.driftDetectionMethod.getWarningZone() : this.fallbackWarningZone;
    }

    public boolean getWarning() {
        return this.isWarningDetected;
    }

    @Override
    public boolean getChange() {
        return this.driftDetectionMethod.getChange();
    }

    @Override
    public double getEstimation() {
        return this.driftDetectionMethod.getEstimation();
    }

    @Override
    public double getDelay() {
        return this.driftDetectionMethod.getDelay();
    }

    @Override
    public double[] getOutput() {
        return this.driftDetectionMethod.getOutput();
    }

    @Override
    public ChangeDetector copy() {
        return new GroCHChangeDetector(this.driftDetectionMethodOption, this.driftDetectionMethod.copy());
    }
}
