/*
 *    ADDM.java
 *
 *    @author Andres L. Suarez-Cetrulo
 *
 *    Evolved from ADWINChangeDetector.java
 *    Copyright (C) 2008 University of Waikato, Hamilton, New Zealand
 *    @author Albert Bifet (abifet at cs dot waikato dot ac dot nz)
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

import com.github.javacliparser.FloatOption;
import moa.core.ObjectRepository;
import moa.core.StringUtils;
import moa.tasks.TaskMonitor;

/**
 * Dual-ADWIN drift and warning detector used with {@code GroCH}.
 *
 * <p>Pairs a more sensitive {@link ADWIN} instance for warning onset detection
 * with a stricter {@link ADWIN} instance for confirmed concept drift signals.</p>
 *
 * <p>Reference:<br>
 * Andres L. Suarez-Cetrulo, Alejandro Cervantes, David Quintana (2026).
 * A growing concept history of recurring classifiers for high-frequency data streams.
 * <i>Neurocomputing</i>, 684, 133506. https://doi.org/10.1016/j.neucom.2026.133506</p>
 *
 * @author Andres L. Suarez-Cetrulo
 * @version $Revision: 1 $
 */
public class ADDM extends AbstractChangeDetector {

    private static final long serialVersionUID = -686319151837368086L;

    protected ADWIN adwinWarning;
    protected ADWIN adwinDrift;

    public FloatOption deltaAdwinWarningOption = new FloatOption("deltaAdwinWarning", 'p',
            "Delta of ADWIN warning detection.", 0.0001, 0.0, 1.0);

    public FloatOption deltaAdwinDriftOption = new FloatOption("deltaAdwinDrift", 'a',
            "Delta of ADWIN drift detection.", 0.00001, 0.0, 1.0);

    protected boolean isWarningDetected;

    @Override
    public void input(double inputValue) {
        this.isWarningDetected = false;

        if (this.adwinWarning == null) {
            resetWarningDetector();
        }
        if (this.adwinDrift == null) {
            resetLearning();
        }
        double errEstimWarn = this.adwinWarning.getEstimation();
        if (this.adwinWarning.setInput(inputValue)) {
            if (this.adwinWarning.getEstimation() > errEstimWarn) {
                this.isWarningZone = true;
                this.isWarningDetected = true;
            }
        }

        double errEstimDrift = this.adwinDrift.getEstimation();
        if (this.adwinDrift.setInput(inputValue)) {
            if (this.adwinDrift.getEstimation() > errEstimDrift) {
                this.isChangeDetected = true;
                this.isWarningZone = false;
            }
        }
        this.delay = 0.0;
        this.estimation = this.adwinDrift.getEstimation();
    }

    /**
     * Returns whether a warning signal triggered on the latest input.
     */
    public boolean getWarning() {
        return this.isWarningDetected;
    }

    public void resetWarningDetector() {
        this.adwinWarning = new ADWIN(this.deltaAdwinWarningOption.getValue());
    }

    public void resetDriftDetector() {
        this.adwinDrift = new ADWIN(this.deltaAdwinDriftOption.getValue());
        this.isChangeDetected = false;
    }

    @Override
    public void resetLearning() {
        this.adwinWarning = new ADWIN(this.deltaAdwinWarningOption.getValue());
        this.adwinDrift = new ADWIN(this.deltaAdwinDriftOption.getValue());
        this.isChangeDetected = false;
        this.isWarningZone = false;
        this.isWarningDetected = false;
    }

    @Override
    public void getDescription(StringBuilder sb, int indent) {
        StringUtils.appendIndented(sb, indent,
                "ADDM (deltaWarning=" + this.deltaAdwinWarningOption.getValue()
                + ", deltaDrift=" + this.deltaAdwinDriftOption.getValue() + ")");
    }

    @Override
    protected void prepareForUseImpl(TaskMonitor monitor, ObjectRepository repository) {
    }
}
