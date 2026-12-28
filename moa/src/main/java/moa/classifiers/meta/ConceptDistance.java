/*
 *    ConceptDistance.java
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

import com.yahoo.labs.samoa.instances.Instances;
import java.io.Serializable;

/**
 * Strategy interface for computing similarity distances between a query window
 * and stored concept topology prototypes in {@link GroCH}.
 *
 * @author Andres L. Suarez-Cetrulo
 * @version $Revision: 1 $
 */
public interface ConceptDistance extends Serializable {

    /**
     * Computes the distance between two sets of instances or prototypes.
     *
     * @param query query instances
     * @param target stored prototype instances
     * @return set-to-set concept distance
     */
    double distance(Instances query, Instances target);

    /**
     * Optional pre-extraction hook executed once per query window before
     * iterating over candidate groups in Concept History.
     *
     * @param query query instances
     * @return extracted primitive matrix, or {@code null} if unused
     */
    default double[][] prepareQuery(Instances query) {
        return null;
    }

    /**
     * Evaluates distance using pre-extracted primitive matrices when supported
     * by the concrete strategy.
     *
     * @param query query instances
     * @param queryMatrix pre-extracted query matrix, or {@code null}
     * @param target target prototype instances
     * @param targetWeights pre-extracted target prototype matrix, or {@code null}
     * @return set-to-set concept distance
     */
    default double distance(Instances query, double[][] queryMatrix, Instances target, double[][] targetWeights) {
        return distance(query, target);
    }
}
