package io.floci.core.deployment;

import io.floci.core.CoreVersion;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.FeatureBuildItem;

/** Build steps of the floci-core extension. */
class FlociCoreProcessor {

    /** The name Quarkus lists among the installed features at startup. */
    static final String FEATURE = "floci-core";

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    /** The runtime jar is not a bean archive, so each bean it provides is registered here. */
    @BuildStep
    AdditionalBeanBuildItem beans() {
        return AdditionalBeanBuildItem.unremovableOf(CoreVersion.class);
    }
}
