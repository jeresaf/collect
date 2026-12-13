package org.odk.collect.android.widgets.interfaces;

import androidx.annotation.Nullable;
import org.javarosa.core.model.data.IAnswerData;


/**
 * @author James Knight
 */
public interface Widget {

    @Nullable
    IAnswerData getAnswer();

    void clearAnswer();
}
