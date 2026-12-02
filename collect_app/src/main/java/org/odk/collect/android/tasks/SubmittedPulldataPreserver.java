package org.odk.collect.android.tasks;

import android.util.Xml;

import androidx.annotation.NonNull;

import org.javarosa.core.model.FormDef;
import org.javarosa.core.model.data.IAnswerData;
import org.javarosa.core.model.instance.TreeElement;
import org.javarosa.core.model.instance.TreeReference;
import org.javarosa.model.xform.XPathReference;
import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import timber.log.Timber;

/**
 * Keeps the values a downloaded entry was submitted with for fields the form fills with
 * {@code pulldata(...)}, e.g. a record's region/district/parish looked up from the data collector.
 * <p>
 * Initializing a form recalculates these from the current media (such as data_collectors.csv), so
 * a correction made after the data collector was reassigned would show another parish and lose
 * the saved village. A correction belongs to the record as submitted, so those values are put back.
 * This is the app-side equivalent of wrapping the calculations in {@code once()}.
 */
final class SubmittedPulldataPreserver {

    private static final String PULLDATA = "pulldata(";

    private final FormDef formDef;
    private final Map<TreeReference, IAnswerData> submittedValues = new LinkedHashMap<>();

    private SubmittedPulldataPreserver(FormDef formDef) {
        this.formDef = formDef;
    }

    /**
     * Call after importing the entry's answers and before {@link FormDef#initialize}.
     */
    static SubmittedPulldataPreserver capture(FormDef formDef, File formXml) {
        SubmittedPulldataPreserver preserver = new SubmittedPulldataPreserver(formDef);

        for (String nodeset : readPulldataCalculateNodesets(formXml)) {
            try {
                TreeReference ref = (TreeReference) new XPathReference(nodeset).getReference();
                // Fields inside repeats resolve ambiguously (null) and are left to the form.
                TreeElement element = formDef.getMainInstance().resolveReference(ref);
                if (element != null && element.getValue() != null) {
                    preserver.submittedValues.put(element.getRef(), element.getValue());
                }
            } catch (RuntimeException e) {
                Timber.w(e, "Could not read submitted value of %s", nodeset);
            }
        }

        return preserver;
    }

    /**
     * Call after {@link FormDef#initialize} to undo recalculation of the captured fields.
     */
    void restore() {
        for (Map.Entry<TreeReference, IAnswerData> submitted : submittedValues.entrySet()) {
            TreeElement element = formDef.getMainInstance().resolveReference(submitted.getKey());
            if (element == null) {
                continue;
            }

            IAnswerData current = element.getValue();
            String currentText = current != null ? current.getDisplayText() : null;
            if (!submitted.getValue().getDisplayText().equals(currentText)) {
                formDef.setValue(submitted.getValue(), submitted.getKey(), true);
            }
        }
    }

    @NonNull
    private static Set<String> readPulldataCalculateNodesets(File formXml) {
        Set<String> nodesets = new LinkedHashSet<>();

        try (InputStream input = new FileInputStream(formXml)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(input, null);

            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && "bind".equals(parser.getName())) {
                    String nodeset = parser.getAttributeValue(null, "nodeset");
                    String calculate = parser.getAttributeValue(null, "calculate");
                    if (nodeset != null && calculate != null && calculate.contains(PULLDATA)) {
                        nodesets.add(nodeset);
                    }
                }
                event = parser.next();
            }
        } catch (Exception e) {
            Timber.w(e, "Could not read pulldata calculations from %s", formXml);
        }

        return nodesets;
    }
}
