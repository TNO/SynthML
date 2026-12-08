////////////////////////////////////////////////////////////////////////////////////////
// Copyright (c) 2023-2026 TNO and Contributors to the GitHub community
//
// This program and the accompanying materials are made available under the terms of the
// Eclipse Public License v2.0 which accompanies this distribution, and is available at
// https://spdx.org/licenses/EPL-2.0.html
//
// SPDX-License-Identifier: EPL-2.0
////////////////////////////////////////////////////////////////////////////////////////

package com.github.tno.pokayoke.transform.track;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.escet.cif.metamodel.cif.declarations.Event;
import org.eclipse.escet.common.java.Pair;
import org.eclipse.escet.common.java.Sets;
import org.eclipse.uml2.uml.Activity;
import org.eclipse.uml2.uml.ActivityNode;
import org.eclipse.uml2.uml.CallBehaviorAction;
import org.eclipse.uml2.uml.ControlNode;
import org.eclipse.uml2.uml.DecisionNode;
import org.eclipse.uml2.uml.InitialNode;
import org.eclipse.uml2.uml.MergeNode;
import org.eclipse.uml2.uml.OpaqueAction;
import org.eclipse.uml2.uml.OpaqueBehavior;
import org.eclipse.uml2.uml.RedefinableElement;

import com.github.tno.synthml.uml.profile.util.PokaYokeUmlProfileUtil;
import com.google.common.base.Verify;
import com.google.common.collect.ImmutableSet;

import fr.lip6.move.pnml.ptnet.PetriNet;
import fr.lip6.move.pnml.ptnet.Transition;

/**
 * Tracks the activity synthesis chain transformations from the UML elements of the input model, to their translation to
 * different formalisms throughout the various steps of the synthesis chain, such as CIF event, Petri net transitions,
 * actions, etc. The UML elements of the input model and CIF events created in the first step of the synthesis chain are
 * named 'original', to distinguish them from the UML elements in the synthesized activity (named 'non-finalized' for
 * placeholder activity nodes, and 'finalized' for their finalized version, see also
 * {@link #addFinalizedUmlElement(RedefinableElement, ActivityNode)}) and from the CIF events created for guard
 * computation or language equivalence check phases of the synthesis chain.
 * <p>
 * This tracking storage contains only 'global' tracing information from transformations in the synthesis chain that is
 * needed by other transformations. Any other 'local' tracing information which is not needed by other transformations
 * is maintained in the individual transformations.
 * </p>
 */
public class SynthesisChainTracking {
    /** The activity being synthesized. */
    private final Activity activity;

    /**
     * The map from CIF events to their tracing info. Gets updated as the activity synthesis chain rewrites, removes, or
     * add events.
     */
    private final Map<Event, EventTraceInfo> cifEventTraceInfo = new LinkedHashMap<>();

    /**
     * The map from the CIF start events related to an atomic non-deterministic behavior to the events and related event
     * tracing info created before the event-based projection step of the synthesis chain, where the start and end
     * events are merged into a single event.
     */
    private final Map<Event, Map<Event, EventTraceInfo>> atomicNonDeterministicEventTraceInfoMap = new LinkedHashMap<>();

    /** The map from Petri net transitions to their corresponding tracing info. */
    private final Map<Transition, TransitionTraceInfo> transitionTraceInfo = new LinkedHashMap<>();

    /**
     * The map from new (in the body of the abstract activity being synthesized) UML activity nodes (placeholder opaque
     * actions, or control nodes from called concrete activities) to their corresponding Petri net transitions.
     */
    private final Map<ActivityNode, Transition> activityNodeToTransition = new LinkedHashMap<>();

    /** The map from a new decision node created from a Petri net place, to its child nodes. */
    private final Map<DecisionNode, Set<ActivityNode>> newDecisionNodeToChildNodes = new LinkedHashMap<>();

    /** The map from a new merge node created from a Petri net place, to its parent nodes. */
    private final Map<MergeNode, Set<ActivityNode>> newMergeNodeToParentNodes = new LinkedHashMap<>();

    /** The map from the finalized UML elements to the non-finalized activity nodes they originate from. */
    private final Map<RedefinableElement, ActivityNode> finalizedElementToActivityNode = new LinkedHashMap<>();

    /** The set containing the events updated after the restoring of decision and merge nodes of concrete activities. */
    private final Set<Event> restoredDecisionMergeNodeEvents = new LinkedHashSet<>();

    public static enum ActionKind {
        START_OPAQUE_BEHAVIOR, END_OPAQUE_BEHAVIOR, COMPLETE_OPAQUE_BEHAVIOR, START_SHADOW, END_SHADOW, COMPLETE_SHADOW,
        START_OPAQUE_ACTION, END_OPAQUE_ACTION, COMPLETE_OPAQUE_ACTION, START_CALL_BEHAVIOR, END_CALL_BEHAVIOR,
        COMPLETE_CALL_BEHAVIOR, CONTROL_NODE;
    }

    public SynthesisChainTracking(Activity activity) {
        Verify.verify(activity != null, "Activity to track cannot be 'null'.");
        this.activity = activity;
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Section dealing with CIF events and the corresponding input UML elements.
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Registers that the given CIF event has been created for the given UML element for the indicated translation
     * purpose.
     *
     * @param cifEvent The CIF event to relate to the UML element.
     * @param purpose The translation purpose.
     * @param umlElement The UML element that relates to the CIF event, or {@code null} if no such element exists.
     * @param effectIdx The effect index. It must be {@code null} for events that are both start and end events, as well
     *     as for start-only events. End-only events must have a non-negative integer effect index.
     * @param isStartEvent {@code true} if the event represents a start event, {@code false} otherwise.
     * @param isEndEvent {@code true} if the event represents an end event, {@code false} otherwise.
     * @param entryGuard The entry guard, or {@code null} if no such guard exists.
     * @param exitGuard The exit guard, or {@code null} if no such guard exists.
     */
    public void addCifEvent(Event cifEvent, UmlToCifTranslationPurpose purpose, RedefinableElement umlElement,
            Integer effectIdx, boolean isStartEvent, boolean isEndEvent, String entryGuard, String exitGuard)
    {
        cifEventTraceInfo.put(cifEvent,
                new EventTraceInfo(purpose, umlElement, effectIdx, isStartEvent, isEndEvent, entryGuard, exitGuard));
    }

    /**
     * Gives the map from CIF start events to the corresponding UML elements (or {@code null}) for the specified
     * translation purpose.
     *
     * @param purpose The translation purpose.
     * @return The map from CIF start events to their corresponding UML elements (or {@code null}) for the specified
     *     translation purpose.
     */
    public Map<Event, RedefinableElement> getStartEventMap(UmlToCifTranslationPurpose purpose) {
        return cifEventTraceInfo.entrySet().stream()
                .filter(e -> e.getValue().getTranslationPurpose().equals(purpose) && e.getValue().isStartEvent())
                .collect(LinkedHashMap::new, (m, e) -> m.put(e.getKey(), e.getValue().getUmlElement()),
                        LinkedHashMap::putAll);
    }

    /**
     * Returns the event tracing info related to the input CIF event.
     *
     * @param cifEvent The CIF event.
     * @return The CIF event tracing info.
     */
    public EventTraceInfo getEventTraceInfo(Event cifEvent) {
        // Sanity check: CIF event must be stored.
        EventTraceInfo eventInfo = cifEventTraceInfo.get(cifEvent);
        Verify.verifyNotNull(eventInfo, "CIF event '" + cifEvent.getName() + "' does not have any tracing info.");
        return eventInfo;
    }

    /**
     * Returns the UML element related to the CIF event, or {@code null} if no such element exists.
     *
     * @param cifEvent The CIF event.
     * @return The related UML element, or {@code null}.
     */
    public RedefinableElement getUmlElement(Event cifEvent) {
        EventTraceInfo eventInfo = getEventTraceInfo(cifEvent);
        return (eventInfo == null) ? null : eventInfo.getUmlElement();
    }

    /**
     * Returns the current CIF events of the given translation purpose, corresponding to the given set of UML elements
     * as considered by the first UML-to-CIF conversion for the synthesis purpose.
     *
     * @param umlElements The set of UML elements, to find the related CIF events. Each UML element must be
     *     non-{@code null}.
     * @param purpose The translation purpose.
     * @return The list of CIF events corresponding to the UML elements.
     */
    public List<Event> getEventsOf(Set<? extends RedefinableElement> umlElements, UmlToCifTranslationPurpose purpose) {
        switch (purpose) {
            case SYNTHESIS: {
                return cifEventTraceInfo.entrySet().stream()
                        .filter(e -> e.getValue().getTranslationPurpose().equals(purpose)
                                && umlElements.contains(e.getValue().getUmlElement()))
                        .map(Map.Entry::getKey).toList();
            }
            case GUARD_COMPUTATION:
            case LANGUAGE_EQUIVALENCE: {
                // For guard computation and the language equivalence check, look at the original element and not the
                // current one.
                return cifEventTraceInfo.entrySet().stream()
                        .filter(e -> e.getValue().getTranslationPurpose().equals(purpose)
                                && umlElements.contains(getOriginalUmlElementForSynthesizedActivityNode(
                                        (ActivityNode)e.getValue().getUmlElement())))
                        .map(Map.Entry::getKey).toList();
            }
            default:
                throw new IllegalArgumentException("Unexpected value: " + purpose);
        }
    }

    /**
     * Gives the list of CIF start events corresponding to the given UML element for the specified translation purpose.
     *
     * @param umlElement The non-{@code null} UML element.
     * @param purpose The translation purpose.
     * @return The list of CIF start events corresponding to the given UML element.
     */
    public List<Event> getStartEventsOf(RedefinableElement umlElement, UmlToCifTranslationPurpose purpose) {
        List<Event> eventsOfElement = cifEventTraceInfo.entrySet().stream()
                .filter(e -> e.getValue().getTranslationPurpose().equals(purpose) && e.getValue().isStartEvent()
                        && e.getValue().getUmlElement() != null && e.getValue().getUmlElement().equals(umlElement))
                .map(Map.Entry::getKey).toList();

        // Before vertical scaling, there should be only one event per UML element.
        Verify.verify(eventsOfElement.size() == 1,
                "Found multiple CIF events corresponding to element '" + umlElement.getName() + "'.");

        return eventsOfElement;
    }

    /**
     * Gives the map from CIF start events to the corresponding CIF end-only events, for the specified translation
     * purpose. If a CIF event is complete, namely it is both a start and end event, the map entry contains the event
     * only in the key while the corresponding value is an empty list.
     *
     * @param purpose The translation purpose.
     * @return The map from CIF start events to their corresponding CIF end-only events.
     */
    public Map<Event, List<Event>> getStartEndOnlyEventMap(UmlToCifTranslationPurpose purpose) {
        Map<Event, List<Event>> result = new LinkedHashMap<>();

        // Get the map of all start events.
        Map<Event, RedefinableElement> startEventMap = getStartEventMap(purpose);

        // Get the end-only events for every start event.
        for (Entry<Event, RedefinableElement> entry: startEventMap.entrySet()) {
            Event startEvent = entry.getKey();
            RedefinableElement umlElement = entry.getValue();

            if (result.containsKey(startEvent)) {
                throw new RuntimeException(
                        "Expected action '" + startEvent.getName() + "' to have a single start event.");
            }

            result.put(startEvent, getEndOnlyEventsOf(umlElement, purpose));
        }

        return result;
    }

    /**
     * Gives the map from CIF start events of non-atomic actions to the corresponding CIF end-only events, for the
     * specified translation purpose. Each map entry is associated with a single UML element. For synthesis, the key is
     * a list containing one CIF start event, and the value contains the corresponding CIF end-only events. For guard
     * computation and language equivalence, each map entry groups all start events originating from that element (e.g.,
     * when the UML element is invoked multiple times) while the value contains the corresponding end-only events for
     * that same UML element.
     *
     * @param purpose The translation purpose.
     * @return The map from CIF start events to their corresponding CIF end-only events.
     */
    public Map<List<Event>, List<Event>> getNonAtomicStartEndOnlyEventMap(UmlToCifTranslationPurpose purpose) {
        switch (purpose) {
            case SYNTHESIS, INTERFACE:
                // Get the map from start events to the corresponding end-only events.
                Map<Event, List<Event>> startEndOnlyEventMap = getStartEndOnlyEventMap(purpose);
                return startEndOnlyEventMap.entrySet().stream()
                        .filter(e -> !isAtomicAction(getEventTraceInfo(e.getKey()).getUmlElement()))
                        .collect(LinkedHashMap::new, (m, e) -> m.put(List.of(e.getKey()), e.getValue()),
                                LinkedHashMap::putAll);
            case GUARD_COMPUTATION:
            case LANGUAGE_EQUIVALENCE:
                // Get the non-atomic start/end-only event map for the synthesis purpose, to then link each
                // synthesis-event with its corresponding guard computation or language equivalence counterparts.
                Map<List<Event>, List<Event>> synthesisPatterns = getNonAtomicStartEndOnlyEventMap(
                        UmlToCifTranslationPurpose.SYNTHESIS);
                return getFinalizedStartToEndOnlyEventMapFromSynthesisPatterns(synthesisPatterns, purpose);
            default:
                throw new IllegalArgumentException("Unexpected value: " + purpose);
        }
    }

    private Map<List<Event>, List<Event>> getFinalizedStartToEndOnlyEventMapFromSynthesisPatterns(
            Map<List<Event>, List<Event>> synthesisPatterns, UmlToCifTranslationPurpose purpose)
    {
        Map<List<Event>, List<Event>> result = new LinkedHashMap<>();

        for (List<Event> synthesisStartEvents: synthesisPatterns.keySet()) {
            // Sanity check: the synthesis start event list must contain exactly one event, since for synthesis purpose
            // there is a single start event for each UML non-atomic behavior.
            Verify.verify(synthesisStartEvents.size() == 1,
                    String.format("Synthesis non-atomic pattern does not contain exactly one start event, found %s.",
                            String.valueOf(synthesisStartEvents.size())));

            RedefinableElement originalElement = getEventTraceInfo(synthesisStartEvents.get(0)).getUmlElement();

            // Get the finalized start event corresponding to the original UML element. These can be multiple, if the
            // synthesis start event has been used multiple times.
            List<Event> finalizedStarts = getFinalizedElementStartEventsForOriginalElement(originalElement, purpose);

            // Get the finalized end-only events corresponding to the original UML element.
            List<Event> finalizedEnds = getFinalizedElementEndOnlyEventsForOriginalElement(originalElement, purpose);

            // Populate the map.
            result.put(finalizedStarts, finalizedEnds);
        }

        return result;
    }

    private List<Event> getEndOnlyEventsOf(RedefinableElement umlElement, UmlToCifTranslationPurpose purpose) {
        return cifEventTraceInfo.entrySet().stream().filter(e -> e.getValue().getTranslationPurpose().equals(purpose))
                .filter(e -> e.getValue().getUmlElement() != null && e.getValue().getUmlElement().equals(umlElement))
                .filter(e -> e.getValue().isEndOnlyEvent()).map(e -> e.getKey()).toList();
    }

    private boolean isAtomicAction(RedefinableElement umlElement) {
        if (umlElement == null) {
            // If the UML element is 'null', the related CIF event represents an internal event (e.g. control node),
            // which is atomic by default.
            return true;
        }

        if (PokaYokeUmlProfileUtil.isFormalElement(umlElement)) {
            return PokaYokeUmlProfileUtil.isAtomic(umlElement);
        } else if (umlElement instanceof CallBehaviorAction cbAction) {
            return isAtomicAction(cbAction.getBehavior());
        }

        // Control nodes are translated as atomic actions; otherwise, nodes are non-atomic by default.
        return umlElement instanceof ControlNode;
    }

    /**
     * Gives the map from CIF start events of non-deterministic actions to the corresponding CIF end-only events, for
     * the specified translation purpose. Each map entry is associated with a single UML element. For synthesis, the key
     * is a list containing one CIF start event, and the value contains the corresponding CIF end-only events. For guard
     * computation and language equivalence, each map entry groups all start events originating from that element (e.g.,
     * when the UML element is invoked multiple times) while the value contains the corresponding end-only events for
     * that same UML element.
     *
     * @param purpose The translation purpose.
     * @return The map from CIF start events to their corresponding CIF end-only events.
     */
    public Map<List<Event>, List<Event>> getNonDeterministicStartEndOnlyEventMap(UmlToCifTranslationPurpose purpose) {
        switch (purpose) {
            case SYNTHESIS, INTERFACE:
                // Get the map from start events to the corresponding end-only events.
                Map<Event, List<Event>> startEndOnlyEventMap = getStartEndOnlyEventMap(purpose);
                return startEndOnlyEventMap.entrySet().stream()
                        .filter(e -> !isDeterministicAction(getEventTraceInfo(e.getKey()).getUmlElement()))
                        .collect(LinkedHashMap::new, (m, e) -> m.put(List.of(e.getKey()), e.getValue()),
                                LinkedHashMap::putAll);
            case GUARD_COMPUTATION:
            case LANGUAGE_EQUIVALENCE:
                // Get the non-deterministic start/end-only event map for the synthesis purpose, to then link each
                // synthesis-event with its corresponding guard computation or language equivalence counterparts.
                Map<List<Event>, List<Event>> synthesisPatterns = getNonDeterministicStartEndOnlyEventMap(
                        UmlToCifTranslationPurpose.SYNTHESIS);
                return getFinalizedStartToEndOnlyEventMapFromSynthesisPatterns(synthesisPatterns, purpose);
            default:
                throw new IllegalArgumentException("Unexpected value: " + purpose);
        }
    }

    private boolean isDeterministicAction(RedefinableElement umlElement) {
        if (umlElement == null) {
            // If the UML element is 'null', the related CIF event represents an internal event (e.g. control node),
            // which is deterministic by default.
            return true;
        }

        if (PokaYokeUmlProfileUtil.isFormalElement(umlElement)) {
            return PokaYokeUmlProfileUtil.isDeterministic(umlElement);
        } else if (umlElement instanceof CallBehaviorAction cbAction) {
            return isDeterministicAction(cbAction.getBehavior());
        }

        // If the element does not have the Poka Yoke profile applied nor is a call behavior, it is deterministic.
        return true;
    }

    /**
     * Returns {@code true} if the event name corresponds to the end of an atomic non-deterministic UML element.
     *
     * @param eventName The name of the CIF event.
     * @return {@code true} if the event name corresponds to the end of an atomic non-deterministic UML element.
     */
    public boolean isAtomicNonDeterministicEndEventName(String eventName) {
        // Find the unique CIF event with the input name.
        List<Event> cifEvents = cifEventTraceInfo.keySet().stream().filter(e -> e.getName().equals(eventName)).toList();
        Verify.verify(cifEvents.size() == 1, "Found more than one CIF event with name: '" + eventName + "'.");

        EventTraceInfo eventInfo = getEventTraceInfo(cifEvents.get(0));
        return isAtomicAction(eventInfo.getUmlElement()) && !(isDeterministicAction(eventInfo.getUmlElement()))
                && eventInfo.isEndEvent();
    }

    /**
     * Checks whether the given non-{@code null} UML element belongs to the elements contained in the pre-synthesis UML
     * model.
     *
     * @param umlElement The non-{@code null} UML element to check.
     * @return {@code true} if the given element belongs to the pre-synthesis UML model, {@code false} otherwise.
     */
    private boolean isOriginalUmlElement(RedefinableElement umlElement) {
        Verify.verifyNotNull(umlElement, "Element cannot be 'null'.");

        return cifEventTraceInfo.values().stream()
                .anyMatch(info -> info.getTranslationPurpose().equals(UmlToCifTranslationPurpose.SYNTHESIS)
                        && info.getUmlElement() instanceof RedefinableElement cifEventUmlElement
                        && cifEventUmlElement.equals(umlElement));
    }

    /**
     * Returns the CIF start events whose corresponding original UML element matches the given one.
     *
     * @param umlElement The UML element.
     * @param purpose The translation purpose.
     * @return The list of CIF start events whose corresponding original UML element matches the given one.
     */
    public List<Event> getStartEventsCorrespondingToOriginalUmlElement(RedefinableElement umlElement,
            UmlToCifTranslationPurpose purpose)
    {
        List<Event> cifEvents;
        if (purpose == UmlToCifTranslationPurpose.SYNTHESIS) {
            cifEvents = getStartEventMap(purpose).entrySet().stream()
                    .filter(e -> e.getValue() instanceof RedefinableElement element && element.equals(umlElement))
                    .map(Map.Entry::getKey).toList();
        } else {
            cifEvents = getStartEventMap(purpose).entrySet().stream()
                    .filter(e -> e.getValue() instanceof RedefinableElement element
                            // Check the original UML element.
                            && getOriginalUmlElementForFinalizedElement(element) != null
                            && getOriginalUmlElementForFinalizedElement(element).equals(umlElement))
                    .map(Map.Entry::getKey).toList();
        }
        return cifEvents;
    }

    /**
     * Removes from the CIF event tracing map the events contained in the given set. If an event is a start event, also
     * its corresponding end events are removed. If all end events of a start event are removed, it updates the
     * corresponding start events tracing info with {@code isStartEvent} and {@code isEndEvent} both set to
     * {@code true}.
     *
     * @param cifEventNamesToRemove The set of names of CIF events to remove.
     * @param purpose The translation purpose.
     */
    public void removeAndUpdateEvents(Set<String> cifEventNamesToRemove, UmlToCifTranslationPurpose purpose) {
        // Get the map from start events to the corresponding end-only events.
        Map<Event, List<Event>> startEndOnlyEventsMap = getStartEndOnlyEventMap(purpose);

        // Create a map from event names to CIF events, for better handling CIF event names.
        Map<String, Event> namesToCifEvents = cifEventTraceInfo.keySet().stream()
                .collect(Collectors.toMap(e -> e.getName(), e -> e));

        // If the event is a start event, add it to the set of events to be removed, together with the corresponding end
        // events. If the event is an end event, add it to the set of event to be removed and store the corresponding
        // start event for later handling.
        Set<Event> eventsToRemove = new LinkedHashSet<>();
        Set<Event> startEventsToUpdate = new LinkedHashSet<>();
        for (String eventName: cifEventNamesToRemove) {
            Event cifEvent = namesToCifEvents.get(eventName);
            Verify.verifyNotNull(cifEvent, "Could not find CIF event '" + eventName + "'.");

            EventTraceInfo eventInfo = getEventTraceInfo(cifEvent);
            Verify.verifyNotNull(eventInfo, "CIF event '" + eventName + "' does not have any tracing info.");
            if (eventInfo.isStartEvent()) {
                // Store the start event and corresponding end-only events to be removed.
                eventsToRemove.add(cifEvent);
                eventsToRemove.addAll(startEndOnlyEventsMap.get(cifEvent));

                // Store the original start/end-only events and their information, per start event they will get merged
                // into, to keep them for later use.
                atomicNonDeterministicEventTraceInfoMap.computeIfAbsent(cifEvent, k -> new LinkedHashMap<>())
                        .put(cifEvent, getEventTraceInfo(cifEvent));
                startEndOnlyEventsMap.get(cifEvent).stream().forEach(
                        e -> atomicNonDeterministicEventTraceInfoMap.get(cifEvent).put(e, getEventTraceInfo(e)));
            } else if (eventInfo.isEndEvent()) {
                // Store the event to be removed, find the corresponding start event for later handling.
                eventsToRemove.add(cifEvent);
                List<Event> startToUpdate = startEndOnlyEventsMap.entrySet().stream()
                        .filter(e -> e.getValue().contains(cifEvent)).map(e -> e.getKey()).toList();
                Verify.verify(startToUpdate.size() == 1,
                        String.format("Found %d start events for end event '%s'.", startToUpdate.size(), eventName));
                Event startEvent = startToUpdate.get(0);
                startEventsToUpdate.add(startEvent);

                // Store the original start/end events and their information, per start event they will get merged into,
                // to keep them for later use.
                atomicNonDeterministicEventTraceInfoMap.computeIfAbsent(startEvent, k -> new LinkedHashMap<>())
                        .put(startEvent, getEventTraceInfo(startEvent));
                atomicNonDeterministicEventTraceInfoMap.get(startEvent).put(cifEvent, getEventTraceInfo(cifEvent));
            }
        }

        // Handle the start events to be updated: if all the corresponding end events have been removed, update its CIF
        // event trace info to also make it an end event.
        for (Event startEvent: startEventsToUpdate) {
            // If all end events have been removed, update the CIF event trace info.
            if (startEndOnlyEventsMap.get(startEvent).stream().allMatch(e -> eventsToRemove.contains(e))) {
                // Sanity check: start event should have a 'null' exit guard.
                Verify.verify(getEventTraceInfo(startEvent).getExitGuard() == null,
                        String.format("Start event '%s' has non-'null' exit guard.", startEvent.getName()));

                // Get the exit guard for all end-only events.
                Set<String> exitGuards = startEndOnlyEventsMap.get(startEvent).stream()
                        .map(e -> getEventTraceInfo(e).getExitGuard()).collect(Collectors.toSet());
                Verify.verify(exitGuards.size() == 1,
                        String.format("Found more than one exit guard for start event '%s'.", startEvent.getName()));
                Verify.verify(
                        startEndOnlyEventsMap.get(startEvent).stream().map(e -> getEventTraceInfo(e).getEntryGuard())
                                .allMatch(g -> g == null),
                        String.format("The end events of '%s' have non-'null' entry guard.", startEvent.getName()));

                // Create a new 'EventTraceInfo' with 'isEndEvent' set to 'true', the exit guard is derived from the
                // end-only events, and overwrite the info in the map.
                EventTraceInfo oldEventTraceInfo = getEventTraceInfo(startEvent);
                EventTraceInfo newEventTraceInfo = new EventTraceInfo(oldEventTraceInfo.getTranslationPurpose(),
                        oldEventTraceInfo.getUmlElement(), oldEventTraceInfo.getEffectIdx(), true, true,
                        oldEventTraceInfo.getEntryGuard(), exitGuards.iterator().next());
                cifEventTraceInfo.put(startEvent, newEventTraceInfo);
            }
        }

        // Remove the CIF event trace info for the events that are to be removed.
        cifEventTraceInfo.keySet().removeAll(eventsToRemove);
    }

    /** Tracing information related to a CIF event. */
    public class EventTraceInfo {
        /** The translation purpose of the CIF event. */
        private final UmlToCifTranslationPurpose purpose;

        /** The UML element related to the CIF event, or {@code null} if no such element exists. */
        private final RedefinableElement umlElement;

        /**
         * The effect index. It is {@code null} for events that are both start and end events, as well as for start-only
         * events. End-only events must have a non-negative integer effect index.
         */
        private final Integer effectIdx;

        /** {@code true} if the event represents a start event, {@code false} otherwise. */
        private final boolean isStartEvent;

        /** {@code true} if the event represents an end event, {@code false} otherwise. */
        private final boolean isEndEvent;

        /**
         * The entry guard of a CIF event represents the outgoing guard of the incoming edge of the activity node
         * related to the CIF event. Can be {@code null} if there is no such guard and for CIF events that do not derive
         * from any concrete activity node, e.g. opaque behaviors.
         */
        private final String entryGuard;

        /**
         * The exit guard of a CIF event represents the incoming guard of the outgoing edge of the activity node related
         * to the CIF event. Can be {@code null} if there is no such guard and for CIF events that do not derive from
         * any concrete activity node, e.g. opaque behaviors.
         */
        private final String exitGuard;

        /**
         * Constructs a new {@link EventTraceInfo}.
         *
         * @param purpose The translation purpose.
         * @param umlElement The UML element that relates to the CIF event, or {@code null} if no such element exists.
         * @param effectIdx The effect index. It is {@code null} for events that are both start and end events, as well
         *     as for start-only events. End-only events must have a non-negative integer effect index.
         * @param isStartEvent {@code true} if the event represents a start event, {@code false} otherwise.
         * @param isEndEvent {@code true} if the event represents an end event, {@code false} otherwise.
         * @param entryGuard The entry guard, or {@code null} if no such guard exists.
         * @param exitGuard The exit guard, or {@code null} if no such guard exists.
         */
        private EventTraceInfo(UmlToCifTranslationPurpose purpose, RedefinableElement umlElement, Integer effectIdx,
                boolean isStartEvent, boolean isEndEvent, String entryGuard, String exitGuard)
        {
            Verify.verify(isStartEvent || isEndEvent, "Event must be a either start event, or an end event, or both.");
            Verify.verify((effectIdx != null) == (!isStartEvent && isEndEvent),
                    "Events that are both start and end events, as well as start-only events, must have null effect index. "
                            + "End-only events must have integer effect index.");
            Verify.verify(effectIdx == null || effectIdx >= 0, "Effect index must not be negative.");
            Verify.verify(effectIdx == null || umlElement != null,
                    "UML element must be non-null if effect index is non-null.");

            this.purpose = purpose;
            this.umlElement = umlElement;
            this.effectIdx = effectIdx;
            this.isStartEvent = isStartEvent;
            this.isEndEvent = isEndEvent;
            this.entryGuard = entryGuard;
            this.exitGuard = exitGuard;
        }

        /**
         * Returns the translation purpose of the CIF event.
         *
         * @return The translation purpose.
         */
        private UmlToCifTranslationPurpose getTranslationPurpose() {
            return purpose;
        }

        /**
         * Returns the UML element that relates to the CIF event, or {@code null} if no such element exists.
         *
         * @return The related UML element, or {@code null}.
         */
        private RedefinableElement getUmlElement() {
            return umlElement;
        }

        /**
         * Returns the effect index of the UML element originally related to the transition. This transition must be an
         * end-only transition, which then always has a non-negative integer effect index.
         *
         * @return The effect index of the related UML element, or {@code null}.
         */
        private Integer getEffectIdx() {
            return effectIdx;
        }

        /**
         * Returns {@code true} if the event represents a start event, {@code false} otherwise.
         *
         * @return {@code true} if the event represents a start event, {@code false} otherwise.
         */
        public boolean isStartEvent() {
            return isStartEvent;
        }

        /**
         * Returns {@code true} if the event represents an end event, {@code false} otherwise.
         *
         * @return {@code true} if the event represents an end event, {@code false} otherwise.
         */
        private boolean isEndEvent() {
            return isEndEvent;
        }

        /**
         * Returns the entry guard, or {@code null} if no such guard exists.
         *
         * @return The entry guard, or {@code null}.
         */
        public String getEntryGuard() {
            return entryGuard;
        }

        /**
         * Returns the exit guard, or {@code null} if no such guard exists.
         *
         * @return The exit guard, or {code null}.
         */
        public String getExitGuard() {
            return exitGuard;
        }

        /**
         * Indicates whether the CIF event is a complete event, i.e., represents both the start and the end of an
         * action.
         *
         * @return {@code true} if the CIF event is both a start and an end event, {@code false} otherwise.
         */
        private boolean isCompleteEvent() {
            return isStartEvent() && isEndEvent();
        }

        /**
         * Indicates whether the CIF event is a start-only event, i.e., represents the start of an action but does not
         * represent the end of the action.
         *
         * @return {@code true} if the CIF event is a start-only event, {@code false} otherwise.
         */
        private boolean isStartOnlyEvent() {
            return isStartEvent() && !isEndEvent();
        }

        /**
         * Indicates whether the CIF event is a end-only event, i.e., represents the end of an action but does not
         * represent the start of the action.
         *
         * @return {@code true} if the CIF event is a end-only event, {@code false} otherwise.
         */
        private boolean isEndOnlyEvent() {
            return !isStartEvent() && isEndEvent();
        }

        /**
         * Return {@code true} if the current event trace info represents an external action of the given activity. An
         * external action corresponds to an opaque behavior, to a call behavior action or to an opaque action.
         *
         * @return {@code true} if the current event trace info represents an external action; {@code false} otherwise.
         */
        public boolean isExternal() {
            return umlElement instanceof OpaqueBehavior || umlElement instanceof CallBehaviorAction
                    || umlElement instanceof OpaqueAction;
        }

        /**
         * Return {@code true} if the current event trace info represents an internal action of the given activity. An
         * internal action corresponds to a UML element which is {@code null} or a control node.
         *
         * @return {@code true} if the current event trace info represents an internal action; {@code false} otherwise.
         */
        public boolean isInternal() {
            return umlElement == null || umlElement instanceof ControlNode;
        }
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Section dealing with Petri net transitions.
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Creates the map from Petri net transitions to CIF events, provided that the map from CIF event to their tracing
     * info is not empty.
     *
     * @param petriNet The Petri net.
     */
    public void addPetriNetTransitions(PetriNet petriNet) {
        Verify.verify(!cifEventTraceInfo.isEmpty(), "The map from CIF event names to their tracing infos is empty.");

        // Create a map from event names to CIF events, for better handling CIF event names.
        Map<String, Event> namesToCifEvents = cifEventTraceInfo.keySet().stream()
                .collect(Collectors.toMap(e -> e.getName(), e -> e));

        // Get Petri net transition list.
        List<Transition> petriNetTransitions = petriNet.getPages().stream()
                .flatMap(p -> p.getObjects().stream().filter(o -> o instanceof Transition).map(Transition.class::cast))
                .toList();

        for (Transition t: petriNetTransitions) {
            // Store the transition and the related CIF event.
            Event cifEvent = namesToCifEvents.get(t.getName().getText());
            Verify.verify(cifEvent != null, "Could not find CIF event for transition '" + t.getName().getText() + "'.");
            TransitionTraceInfo transitionInfo = new TransitionTraceInfo(Set.of(cifEvent));
            transitionTraceInfo.put(t, transitionInfo);
        }
    }

    /**
     * Merges the transitions composing a pattern. The end transitions' entries are removed from the tracker's internal
     * map. The start transition's entry gets an updated tracing info, storing all the merged events.
     *
     * @param startEndTransitions The map from transition related to a start CIF event to the transitions related to the
     *     corresponding CIF end events to be merged.
     */
    public void mergeTransitionPatterns(Map<Transition, List<Transition>> startEndTransitions) {
        for (Entry<Transition, List<Transition>> startEndTransition: startEndTransitions.entrySet()) {
            Transition startTransition = startEndTransition.getKey();
            List<Transition> endTransitions = startEndTransition.getValue();

            // Collect the start event and the end events.
            Set<Event> patternEvents = new LinkedHashSet<>();
            patternEvents.addAll(transitionTraceInfo.get(startTransition).getCifEvents());
            patternEvents.addAll(
                    endTransitions.stream().flatMap(t -> transitionTraceInfo.get(t).getCifEvents().stream()).toList());

            // Create a new transition tracing info.
            TransitionTraceInfo mergedTransitionInfo = new TransitionTraceInfo(patternEvents);

            // Remove end transitions' entries from the transition map.
            transitionTraceInfo.keySet().removeAll(endTransitions);

            // Update start transition entry with the merged transition tracing info.
            transitionTraceInfo.put(startTransition, mergedTransitionInfo);
        }
    }

    /** Tracing information related to a Petri net transition. */
    class TransitionTraceInfo {
        /**
         * The CIF events related to the Petri net transition. If the set contains only a single event, this can be
         * either a start or an end event (or both). If the set contains multiple events, these must compose a complete
         * "pattern", i.e. one single start-only event along with all its related end-only events.
         */
        private final Set<Event> cifEvents;

        /**
         * Create a new transition trace info, after some validation checks. If the input CIF event set contains only a
         * single event, this can be either a start or an end event (or both). If the set contains multiple events,
         * these must compose a complete "pattern", i.e. one single start-only event along with all its related end-only
         * events.
         *
         * @param cifEvents The set of CIF events for the tracing info.
         */
        private TransitionTraceInfo(Set<Event> cifEvents) {
            Verify.verifyNotNull(cifEvents, "CIF event set cannot be null.");
            Verify.verify(cifEvents.size() > 0, "CIF event set cannot be empty.");
            Verify.verify(cifEventTraceInfo.keySet().containsAll(cifEvents),
                    "All CIF events must be contained in the CIF event tracing info map.");

            if (cifEvents.size() > 1) {
                // The events must compose a pattern: single start-only event, one or more end-only events, all
                // referring to the same UML element, all with the same translation purpose, and the effect indexes that
                // are coherent with the UML element effects cardinality.
                List<Event> startEvents = cifEvents.stream().filter(e -> getEventTraceInfo(e).isStartOnlyEvent())
                        .toList();
                Verify.verify(startEvents.size() == 1, String.format("Found %d start-only events within events '%s'.",
                        startEvents.size(), String.join(",", cifEvents.stream().map(e -> e.getName()).toList())));

                List<Event> endEvents = cifEvents.stream().filter(e -> getEventTraceInfo(e).isEndOnlyEvent()).toList();
                Verify.verify(endEvents.size() >= 1, "There must be at least one end-only event.");

                Verify.verify(startEvents.size() + endEvents.size() == cifEvents.size(),
                        "Events that are both start- and end-events are not supported for merged patterns.");

                Set<RedefinableElement> umlElements = cifEvents.stream().map(e -> getEventTraceInfo(e).getUmlElement())
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                Verify.verify(umlElements.size() == 1,
                        String.format("Events must refer to a single UML element, found %d.", umlElements.size()));

                Verify.verify(
                        cifEvents.stream()
                                .allMatch(e -> getEventTraceInfo(e).getTranslationPurpose()
                                        .equals(UmlToCifTranslationPurpose.SYNTHESIS)),
                        "All events must have 'synthesis' translation purpose.");

                // If the UML element is a non-shadowed call behavior action, consider the called opaque behavior.
                RedefinableElement umlElement = getEventTraceInfo(cifEvents.iterator().next()).getUmlElement();
                if (umlElement instanceof CallBehaviorAction cbAction
                        && !PokaYokeUmlProfileUtil.isShadowedCallBehavior(cbAction))
                {
                    umlElement = cbAction.getBehavior();
                }

                // Collect all effect indexes and the number of effects of the UML element. Check if the CIF events
                // tracing info effect indexes are the same numbers as the UML element's effects. Verify that there are
                // no additional effect indexes.
                Set<Integer> eventsEffectIdxs = endEvents.stream().map(e -> getEventTraceInfo(e).getEffectIdx())
                        .collect(Collectors.toCollection(LinkedHashSet::new));

                int umlElemEffectSize = PokaYokeUmlProfileUtil.getEffects(umlElement).size();
                for (int i = 0; i < umlElemEffectSize; i++) {
                    Verify.verify(eventsEffectIdxs.contains(i),
                            String.format("Effect index %d of UML element '%s' is missing.", i, umlElement.getName()));
                    eventsEffectIdxs.remove(i);
                }
                Verify.verify(eventsEffectIdxs.isEmpty(),
                        String.format("The set of CIF events contains unexpected indexes: %s.",
                                String.join(", ", eventsEffectIdxs.stream().map(i -> String.valueOf(i)).toList())));
            }

            this.cifEvents = cifEvents;
        }

        /**
         * Returns the set of CIF events linked to the transition.
         *
         * @return The CIF events.
         */
        private Set<Event> getCifEvents() {
            return Collections.unmodifiableSet(cifEvents);
        }

        /**
         * Returns the single CIF event associated to the transition tracing info. If more than one CIF event is
         * present, throws an error.
         *
         * @return The CIF event linked to the transition tracing info.
         */
        private Event getSingleCifEvent() {
            Verify.verify(cifEvents.size() == 1, "Found more than one CIF event.");
            return cifEvents.iterator().next();
        }

        /**
         * Indicates whether the transition relates to a merged (rewritten) non-atomic pattern.
         *
         * @return {@code true} if the transition is merged, {@code false} otherwise.
         */
        private boolean isMergedTransition() {
            // If the transition tracing info contains more than one event, it represent a merged (rewritten) pattern.
            return cifEvents.size() > 1;
        }

        /**
         * Indicates whether the transition relates to a CIF event that is both a start and end event (e.g. related to
         * an atomic opaque behavior) or if the transition relates to a merged (rewritten) non-atomic pattern.
         *
         * @return {@code true} if the transition is merged or is related to a start and end CIF event, {@code false}
         *     otherwise.
         */
        private boolean isCompleteTransition() {
            if (isMergedTransition()) {
                return true;
            }

            // If the transition is not merged, it has a single CIF event, and we can query if that is complete.
            EventTraceInfo eventInfo = getEventTraceInfo(getSingleCifEvent());
            return eventInfo.isCompleteEvent();
        }

        /**
         * Indicates whether the transition relates to a CIF event that is a start-only event, i.e., represents the
         * start of an action but does not represent the end of the action.
         *
         * @return {@code true} if the transition is start-only, {@code false} otherwise.
         */
        private boolean isStartOnlyTransition() {
            if (isMergedTransition()) {
                return false;
            }

            // If the transition is not merged, it has a single CIF event, and we can query if that is start-only.
            EventTraceInfo eventInfo = getEventTraceInfo(getSingleCifEvent());
            return eventInfo.isStartOnlyEvent();
        }

        /**
         * Indicates whether the transition relates to a CIF event that is a end-only event, i.e., represents the end of
         * an action but does not represent the start of the action.
         *
         * @return {@code true} if the transition is end-only, {@code false} otherwise.
         */
        private boolean isEndOnlyTransition() {
            if (isMergedTransition()) {
                return false;
            }

            // If the transition is not merged, it has a single CIF event, and we can query if that is end-only.
            EventTraceInfo eventInfo = getEventTraceInfo(getSingleCifEvent());
            return eventInfo.isEndOnlyEvent();
        }

        /**
         * Returns the UML element originally related to the transition, or {@code null} if no such element exists.
         *
         * @return The related UML element, or {@code null}.
         */
        private RedefinableElement getUmlElement() {
            // If the transition is not merged, it has a single CIF event, and we can query the UML element related to
            // it. If the transition is merged, all CIF events are related to the same UML element, so we can query the
            // first one.
            Event cifEvent = cifEvents.iterator().next();
            EventTraceInfo eventInfo = getEventTraceInfo(cifEvent);
            return eventInfo.getUmlElement();
        }

        /**
         * Returns the effect index of the UML element originally related to the transition, if it is end-only. End-only
         * events must have a non-negative integer effect index.
         *
         * @return The effect index of the related UML element.
         */
        private int getEffectIdx() {
            // Sanity check: the transition should be related to a end-only CIF event.
            Verify.verify(isEndOnlyTransition(), "Effect index is valid exlusively for end-only CIF events.");

            // The transition is not merged, thus it has a single CIF event, and we query its related effect index.
            EventTraceInfo eventInfo = getEventTraceInfo(getSingleCifEvent());
            return eventInfo.getEffectIdx();
        }
    }

    /**
     * Return the UML element corresponding to the given Petri net transition. It can be {@code null} if the transition
     * corresponds to no UML element.
     *
     * @param transition The Petri net transition.
     * @return The corresponding UML element, or {@code null} (e.g. for temporary petrification actions).
     */
    public RedefinableElement getUmlElement(Transition transition) {
        TransitionTraceInfo transitionInfo = transitionTraceInfo.get(transition);
        Verify.verifyNotNull(transitionInfo,
                String.format("Transition '%s' does not have any tracing info.", transition.getName()));
        return transitionInfo.getUmlElement();
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Section dealing with intermediate UML nodes.
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Stores an activity node of the synthesized activity (either an activity node of any called concrete activity or a
     * non-finalized UML opaque action) and the Petri net transition it originates from.
     * <p>
     * A non-finalized opaque action represents a 'placeholder' UML element, that will later be finalized in the
     * synthesis chain. It has no guard nor effects. It can be finalized into an opaque action with guard and/or
     * effects, or into a call behavior action.
     * </p>
     * <p>
     * The synthesis tracker stores the non-finalized opaque actions even when they might be destroyed in the
     * finalization synthesis chain step, and might no longer be present in the intermediate and final UML models.
     * </p>
     *
     * @param activityNode The activity node.
     * @param transition The Petri net transition.
     */
    public void addActivityNode(ActivityNode activityNode, Transition transition) {
        // Sanity check: ensure that there are no duplications in the activity node to transition map.
        Verify.verify(!activityNodeToTransition.containsValue(transition), String.format(
                "Transition '%s' already present in the activity node to transition map.", transition.getName()));
        Verify.verify(!activityNodeToTransition.containsKey(activityNode), String.format(
                "Activity node '%s' already present in the activity node to transition map.", activityNode.getName()));

        activityNodeToTransition.put(activityNode, transition);
    }

    /**
     * Returns the Petri net transition tracing info corresponding to the given activity node, or {@code null} if no
     * transition exists.
     *
     * @param node The activity node.
     * @return The transition tracing info related to the activity node, or {@code null}.
     */
    private TransitionTraceInfo getTransitionTraceInfo(ActivityNode node) {
        Transition transition = activityNodeToTransition.get(node);
        if (transition == null) {
            return null;
        }
        TransitionTraceInfo transitionInfo = transitionTraceInfo.get(transition);
        Verify.verifyNotNull(transitionInfo,
                String.format("Transition '%s' does not have any tracing info.", transition.getName().getText()));
        return transitionInfo;
    }

    /**
     * Returns the kind of activity node the given action should translate to, based on the UML element the action
     * originates from, and whether its parts were merged back during the synthesis chain.
     *
     * @param action The UML action created in the body of the newly synthesized activity.
     * @return An enumeration defining the kind of activity node the action should translate to.
     */
    public ActionKind getActionKind(OpaqueAction action) {
        TransitionTraceInfo transitionInfo = getTransitionTraceInfo(action);
        Verify.verifyNotNull(transitionInfo, String
                .format("The transition tracing information related to action '%s' is 'null'.", action.getName()));

        RedefinableElement umlElement = transitionInfo.getUmlElement();

        if (umlElement instanceof OpaqueBehavior) {
            if (transitionInfo.isCompleteTransition()) {
                return ActionKind.COMPLETE_OPAQUE_BEHAVIOR;
            } else if (transitionInfo.isStartOnlyTransition()) {
                return ActionKind.START_OPAQUE_BEHAVIOR;
            } else {
                Verify.verify(transitionInfo.isEndOnlyTransition(), "Expected an end-only event.");
                return ActionKind.END_OPAQUE_BEHAVIOR;
            }
        }

        if (umlElement instanceof OpaqueAction) {
            if (transitionInfo.isCompleteTransition()) {
                return ActionKind.COMPLETE_OPAQUE_ACTION;
            } else if (transitionInfo.isStartOnlyTransition()) {
                return ActionKind.START_OPAQUE_ACTION;
            } else {
                Verify.verify(transitionInfo.isEndOnlyTransition(), "Expected an end-only event.");
                return ActionKind.END_OPAQUE_ACTION;
            }
        }

        if (umlElement instanceof CallBehaviorAction cbAction) {
            if (PokaYokeUmlProfileUtil.isShadowedCallBehavior(cbAction)) {
                if (transitionInfo.isCompleteTransition()) {
                    return ActionKind.COMPLETE_SHADOW;
                } else if (transitionInfo.isStartOnlyTransition()) {
                    return ActionKind.START_SHADOW;
                } else {
                    Verify.verify(transitionInfo.isEndOnlyTransition(), "Expected an end-only event.");
                    return ActionKind.END_SHADOW;
                }
            } else { // Non-shadowed call behavior.
                if (transitionInfo.isCompleteTransition()) {
                    return ActionKind.COMPLETE_CALL_BEHAVIOR;
                } else if (transitionInfo.isStartOnlyTransition()) {
                    return ActionKind.START_CALL_BEHAVIOR;
                } else {
                    Verify.verify(transitionInfo.isEndOnlyTransition(), "Expected an end-only event.");
                    return ActionKind.END_CALL_BEHAVIOR;
                }
            }
        }

        throw new RuntimeException(
                "A non-finalized opaque action can only be related to opaque behaviors, call behavior actions and opaque actions.");
    }

    /**
     * Returns the UML element originally related to the activity node, or {@code null} if no such element exists.
     *
     * @param node The activity node.
     * @return The related UML element, or {@code null}.
     */
    public RedefinableElement getUmlElement(ActivityNode node) {
        TransitionTraceInfo transitionInfo = getTransitionTraceInfo(node);
        return (transitionInfo == null) ? null : transitionInfo.getUmlElement();
    }

    /**
     * Returns the effect index of the UML element originally related to the opaque action. It is {@code null} for
     * events that are both start and end events, as well as for start-only events. End-only events must have a
     * non-negative integer effect index.
     *
     * @param action The opaque action.
     * @return The effect index of the related UML element, or {@code null}.
     */
    public int getEffectIdx(OpaqueAction action) {
        TransitionTraceInfo transitionInfo = getTransitionTraceInfo(action);
        Verify.verifyNotNull(transitionInfo, String
                .format("The transition tracing information related to action '%s' is 'null'.", action.getName()));
        return transitionInfo.getEffectIdx();
    }

    /**
     * Return the entry guard of the given node, or {@code null} if there is no such guard.
     *
     * @param node The activity node.
     * @return The entry guard of the given node, or {@code null} if there is no such guard.
     */
    public String getEntryGuard(ActivityNode node) {
        // Find the CIF events related to the given node.
        TransitionTraceInfo transitionInfo = getTransitionTraceInfo(node);
        Verify.verifyNotNull(transitionInfo,
                String.format("The transition tracing information related to node '%s' is 'null'.", node.getName()));
        Set<Event> cifEvents = transitionInfo.getCifEvents();

        // Find the start event, and get the entry guard.
        Set<String> entryGuards = cifEvents.stream().map(e -> getEventTraceInfo(e))
                .filter(e -> e != null && e.isStartEvent()).map(e -> e.getEntryGuard()).collect(Collectors.toSet());
        Verify.verify(entryGuards.size() <= 1,
                String.format("Found multiple entry guards of node '%s'.", node.getName()));

        return entryGuards.isEmpty() ? null : entryGuards.iterator().next();
    }

    /**
     * Return the exit guard of the given node, or {@code null} if there is no such guard.
     *
     * @param node The activity node.
     * @return The exit guard of the given node, or {@code null} if there is no such guard.
     */
    public String getExitGuard(ActivityNode node) {
        // Find the CIF events related to the given node.
        TransitionTraceInfo transitionInfo = getTransitionTraceInfo(node);
        Verify.verifyNotNull(transitionInfo,
                String.format("The transition tracing information related to node '%s' is 'null'.", node.getName()));
        Set<Event> cifEvents = transitionInfo.getCifEvents();

        // Find the end events, and get the exit guards.
        Set<String> exitGuards = cifEvents.stream().map(e -> getEventTraceInfo(e))
                .filter(e -> e != null && e.isEndEvent()).map(e -> e.getExitGuard()).collect(Collectors.toSet());
        Verify.verify(exitGuards.size() <= 1,
                String.format("Found multiple exit guards of node '%s'.", node.getName()));

        return exitGuards.isEmpty() ? null : exitGuards.iterator().next();
    }

    /**
     * Returns {@code true} if the Petri net transition related to the activity node is a start-only transition.
     *
     * @param node The activity node.
     * @return {@code true} if the activity node is related to a start-only transition, {@code false} otherwise.
     */
    private boolean isStartOnlyAction(ActivityNode node) {
        TransitionTraceInfo transitionInfo = getTransitionTraceInfo(node);
        Verify.verifyNotNull(transitionInfo,
                String.format("The transition tracing information related to node '%s' is 'null'.", node.getName()));
        return transitionInfo.isStartOnlyTransition();
    }

    /**
     * Returns {@code true} if the Petri net transition related to the activity node is an end-only transition.
     *
     * @param node The activity node.
     * @return {@code true} if the activity node is related to an end-only transition, {@code false} otherwise.
     */
    private boolean isEndOnlyAction(ActivityNode node) {
        TransitionTraceInfo transitionInfo = getTransitionTraceInfo(node);
        Verify.verifyNotNull(transitionInfo,
                String.format("The transition tracing information related to node '%s' is 'null'.", node.getName()));
        return transitionInfo.isEndOnlyTransition();
    }

    /**
     * Returns {@code true} if the Petri net transition related to the activity node is a complete transition.
     *
     * @param node The activity node.
     * @return {@code true} if the activity node is related to a complete transition, {@code false} otherwise.
     */
    private boolean isCompleteAction(ActivityNode node) {
        TransitionTraceInfo transitionInfo = getTransitionTraceInfo(node);
        Verify.verifyNotNull(transitionInfo,
                String.format("The transition tracing information related to node '%s' is 'null'.", node.getName()));
        return transitionInfo.isCompleteTransition();
    }

    /**
     * Removes the temporary actions created for petrification in the internal mappings. Specifically targeted at the
     * single source and single sink "__start" and "__end" events.
     */
    public void removeTemporaryPetrificationActions() {
        // Removes temporary actions created for petrification. Store the related transitions.
        Set<OpaqueAction> actionsToRemove = new LinkedHashSet<>();
        Set<Transition> transitionsToRemove = new LinkedHashSet<>();
        for (Entry<ActivityNode, Transition> entry: activityNodeToTransition.entrySet()) {
            if (entry.getKey() instanceof OpaqueAction action
                    && (action.getName().equals("__start") || action.getName().equals("__end")))
            {
                actionsToRemove.add(action);
                transitionsToRemove.add(entry.getValue());
            }
        }

        // Sanity check: actions with double underscores in their names should be temporary petrification actions.
        Verify.verify(actionsToRemove.stream().allMatch(a -> isTemporaryPetrificationAction(a)),
                "Found non-temporary actions with double underscore in their name.");

        // Sanity check: the temporary actions should be called '__start' and '__end'. There can be more than two
        // temporary actions, depending on the activity structure.
        Verify.verify(
                actionsToRemove.stream().map(a -> a.getName()).collect(Collectors.toSet())
                        .equals(Set.of("__start", "__end")),
                "Expected temporary petrification actions to be present, and called '__start' and '__end'.");

        // Remove temporary actions.
        activityNodeToTransition.keySet().removeAll(actionsToRemove);

        // Remove the transitions corresponding to temporary actions. Store the corresponding CIF events.
        Set<Event> eventsToRemove = transitionsToRemove.stream()
                .flatMap(t -> transitionTraceInfo.get(t).getCifEvents().stream()).collect(Collectors.toSet());
        transitionTraceInfo.keySet().removeAll(transitionsToRemove);

        // Remove the corresponding CIF events.
        cifEventTraceInfo.keySet().removeAll(eventsToRemove);
    }

    /**
     * Returns {@code true} if the opaque action is a temporary petrification action, i.e. if its corresponding UML
     * element is {@code null}.
     *
     * @param action The opaque action.
     * @return {@code true} if the action is a temporary petrification action, {@code false} otherwise.
     */
    public boolean isTemporaryPetrificationAction(OpaqueAction action) {
        return getUmlElement(action) == null;
    }

    /**
     * Returns the set of temporary petrification actions, i.e. actions whose corresponding UML element is {@code null}.
     *
     * @return The set of temporary petrification actions.
     */
    public Set<OpaqueAction> getTemporaryPetrificationActions() {
        return activityNodeToTransition.keySet().stream()
                .filter(a -> a instanceof OpaqueAction action && isTemporaryPetrificationAction(action))
                .map(OpaqueAction.class::cast).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Checks whether the given non-{@code null} UML element belongs to the UML activity being synthesized. Note that
     * this method always checks for a UML element belong to the synthesized activity as generated for the 'synthesis'
     * purpose, not any later synthesis, like for guard computation.
     *
     * @param umlElement The non-{@code null} UML element to check.
     * @return {@code true} if the input element belongs to the UML activity being synthesized, {@code false} otherwise.
     */
    public boolean belongsToSynthesizedActivity(RedefinableElement umlElement) {
        Verify.verifyNotNull(umlElement, "Element cannot be 'null'.");
        return umlElement.eContainer().equals(activity);
    }

    /**
     * Returns the original UML element for which the given (non-finalized) activity node in the synthesized activity
     * was created, or {@code null} if no such element exists.
     *
     * @param node The (non-finalized) activity node in the synthesized activity.
     * @return The related original UML element, or {@code null} if no such UML element exists.
     */
    public RedefinableElement getOriginalUmlElementForSynthesizedActivityNode(ActivityNode node) {
        // Precondition check.
        Verify.verify(belongsToSynthesizedActivity(node),
                String.format("UML element '%s' does not belong to the synthesized activity.", node.getName()));

        Transition transition = activityNodeToTransition.get(node);
        return (transition == null) ? null : getUmlElement(transition);
    }

    /**
     * Stores the new decision or merge node created as the translation of a Petri net place, and its child or parent
     * node respectively, for later handling.
     *
     * @param newNode The new decision or merge node introduced as a translation of a Petri net place.
     * @param activityNode The child or parent node of {@code newNode}, if {@code newNode} is a decision or merge node,
     *     respectively.
     */
    public void addDecisionOrMergePatternNodes(ActivityNode newNode, ActivityNode activityNode) {
        if (newNode instanceof DecisionNode decisionNode) {
            newDecisionNodeToChildNodes.computeIfAbsent(decisionNode, k -> new LinkedHashSet<>()).add(activityNode);
        } else if (newNode instanceof MergeNode mergeNode) {
            newMergeNodeToParentNodes.computeIfAbsent(mergeNode, k -> new LinkedHashSet<>()).add(activityNode);
        } else {
            throw new RuntimeException(
                    String.format("Node '%s' is neither a decision nor a merge node.", newNode.getName()));
        }
    }

    /**
     * Returns the map from the new decision node created as the translation of a Petri net place, and its child nodes.
     *
     * @return The map from new decision node to their child nodes.
     */
    public Map<DecisionNode, Set<ActivityNode>> getDecisionChildNodes() {
        return newDecisionNodeToChildNodes;
    }

    /**
     * Returns the map from the new merge node created as the translation of a Petri net place, and its parent nodes.
     *
     * @return The map from new merge node to their parent nodes.
     */
    public Map<MergeNode, Set<ActivityNode>> getMergeParentNodes() {
        return newMergeNodeToParentNodes;
    }

    /**
     * Updates the event tracing information for the specified decision or merge nodes. This method performs the
     * following steps:
     * <ul>
     * <li>Sets the entry and exit guards of the given nodes to {@code null}, indicating that the node has been restored
     * and now represents the merging of multiple activity nodes derived from a single decision or merge node in a
     * called concrete activity.</li>
     * <li>Ensures that only one CIF event and one Petri net transition are kept, since all merged nodes refer to the
     * same original UML element. Tracking multiple transitions and events is unnecessary. Thus, this method deletes all
     * other related nodes from the tracker, along with their associated Petri net transitions and CIF events, as they
     * are now redundant.</li>
     * </ul>
     *
     * @param nodesToUpdate The set of activity nodes to update.
     * @param nodesToRemove The set of UML elements to be removed.
     */
    public void updateConcreteDecisionMergeNodesAndEdges(List<ActivityNode> nodesToUpdate,
            List<ActivityNode> nodesToRemove)
    {
        // Sanity check: all nodes must be decision or merge nodes.
        Verify.verify(nodesToUpdate.stream().allMatch(n -> n instanceof DecisionNode || n instanceof MergeNode),
                "Only decision or merge nodes are allowed to be updated.");
        Verify.verify(nodesToRemove.stream().allMatch(n -> n instanceof DecisionNode || n instanceof MergeNode),
                "Only decision or merge nodes are allowed to be removed.");

        // Update the CIF event tracing info corresponding the nodes to be updated.
        Set<Transition> transitions = nodesToUpdate.stream().map(activityNodeToTransition::get)
                .collect(Collectors.toSet());
        Set<Event> eventsToUpdate = transitions.stream()
                .flatMap(t -> transitionTraceInfo.get(t).getCifEvents().stream()).collect(Collectors.toSet());

        for (Event event: eventsToUpdate) {
            // Create a new 'EventTraceInfo' where the entry guard and the exit guard are both 'null', to identify that
            // the restoring is done.
            EventTraceInfo oldEventTraceInfo = getEventTraceInfo(event);
            EventTraceInfo newEventTraceInfo = new EventTraceInfo(oldEventTraceInfo.getTranslationPurpose(),
                    oldEventTraceInfo.getUmlElement(), oldEventTraceInfo.getEffectIdx(),
                    oldEventTraceInfo.isStartEvent(), oldEventTraceInfo.isEndEvent(), null, null);
            cifEventTraceInfo.put(event, newEventTraceInfo);
        }

        // Remove activity nodes from the internal map and the corresponding transition and CIF event tracing info.
        Set<Transition> transitionToRemove = nodesToRemove.stream().map(activityNodeToTransition::get)
                .collect(Collectors.toSet());
        Set<Event> tentativeEventsToRemove = transitionToRemove.stream()
                .flatMap(t -> transitionTraceInfo.get(t).getCifEvents().stream()).collect(Collectors.toSet());

        // Multiple Petri net transitions may reference the same CIF event: if any other transition refers to a CIF
        // event that is marked for deletion, it should not be deleted.
        Set<Transition> transitionsToKeep = Sets.difference(transitionTraceInfo.keySet(), transitionToRemove);
        Set<Event> eventsToKeep = transitionsToKeep.stream()
                .flatMap(t -> transitionTraceInfo.get(t).getCifEvents().stream()).collect(Collectors.toSet());
        Set<Event> eventsToRemove = Sets.difference(tentativeEventsToRemove, eventsToKeep);

        // Store the now-obsolete pre-restoration events that are to be removed.
        restoredDecisionMergeNodeEvents.addAll(eventsToRemove);

        // Remove the obsolete nodes, transitions and events from the tracker.
        activityNodeToTransition.keySet().removeAll(nodesToRemove);
        transitionTraceInfo.keySet().removeAll(transitionToRemove);
        cifEventTraceInfo.keySet().removeAll(eventsToRemove);
        newDecisionNodeToChildNodes.keySet().removeAll(nodesToRemove);
        newDecisionNodeToChildNodes.values().forEach(v -> v.removeAll(nodesToRemove));
        newMergeNodeToParentNodes.keySet().removeAll(nodesToRemove);
        newMergeNodeToParentNodes.values().forEach(v -> v.removeAll(nodesToRemove));
        atomicNonDeterministicEventTraceInfoMap.keySet().removeAll(eventsToRemove);
        atomicNonDeterministicEventTraceInfoMap.values().stream().forEach(v -> v.keySet().removeAll(eventsToRemove));
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Section dealing with name uniqueness, between non-finalized and finalized UML elements.
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /** Ensures activity nodes with the same name refer to the same original UML element. */
    public void ensureUniqueNamesByOriginalUmlElement() {
        // Create a map from names to a map of original UML element to activity nodes with the same name.
        Map<String, Map<RedefinableElement, List<ActivityNode>>> namesToOriginalElementToNodes = new LinkedHashMap<>();
        for (ActivityNode node: activity.getNodes()) {
            // If original UML element related to the node is 'null', the node refers to a control node or to Petrify's
            // temporary start/end nodes. We can avoid renaming them, since Petrify's nodes will be deleted and control
            // node's names will be deleted in later steps of the synthesis chain. The cast to 'RedefinableElement' is
            // needed to call the correct version of the overloaded method 'getOriginalUmlElement', namely the version
            // that deals with finalized UML elements.
            RedefinableElement originalElement = getOriginalUmlElementForFinalizedElement(node);
            if (originalElement == null) {
                Verify.verify(
                        node instanceof ControlNode
                                || (node instanceof OpaqueAction action && isTemporaryPetrificationAction(action)),
                        String.format(
                                "Node '%s' is not a control node or a Petrify's temporary action, but refers to a 'null' original UML element.",
                                node.getName()));
                continue;
            }

            namesToOriginalElementToNodes.computeIfAbsent(node.getName(), k -> new LinkedHashMap<>())
                    .computeIfAbsent(getOriginalUmlElementForFinalizedElement(node), k -> new ArrayList<>()).add(node);
        }

        // Rename the activity nodes that refer to different original UML elements.
        for (Entry<String, Map<RedefinableElement, List<ActivityNode>>> entry: namesToOriginalElementToNodes
                .entrySet())
        {
            String baseName = entry.getKey();
            Collection<List<ActivityNode>> sameNameNodes = entry.getValue().values();

            // If all nodes with the same name refer to just one original UML element, do not rename.
            if (sameNameNodes.size() <= 1) {
                continue;
            }

            // Rename if the activity nodes refer to different original UML elements.
            int suffix = 1;
            for (List<ActivityNode> nodes: sameNameNodes) {
                String uniqueName = baseName + "_" + suffix;
                for (ActivityNode node: nodes) {
                    node.setName(uniqueName);
                }

                suffix++;
            }
        }
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Section dealing with finalized UML elements and synthesized UML elements.
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Registers that the given finalized UML element has been created, as the result of the finalization of the given
     * activity node. A finalized UML element represents an element belonging to the synthesized activity, and can be of
     * three kinds if the element did not belong to an existing concrete activity:
     * <ul>
     * <li>it is an opaque action including guard and effects, if it represents a start-only or end-only event</li>
     * <li>it is a call behavior, if it represents a complete event</li>
     * <li>it is a control node, e.g., a decision/merge node</li>
     * </ul>
     * If the element belonged to an existing concrete activity, it can be of any allowed type.
     *
     * @param finalizedElement The finalized UML element.
     * @param node The activity node.
     */
    public void addFinalizedUmlElement(RedefinableElement finalizedElement, ActivityNode node) {
        // Sanity check: ensure that the finalized UML element and the activity node are not present in the map.
        Verify.verify(!finalizedElementToActivityNode.containsKey(finalizedElement), String.format(
                "Finalized UML element '%s' is already contained in the tracker mapping.", finalizedElement.getName()));
        Verify.verify(!finalizedElementToActivityNode.values().contains(node), String.format(
                "Node '%s' is already contained in the finalized UML element tracker mapping.", node.getName()));
        Verify.verify(
                finalizedElement instanceof OpaqueAction || finalizedElement instanceof CallBehaviorAction
                        || finalizedElement instanceof ControlNode,
                "Expected a finalized UML element to be either an opaque action, a call behavior action, or a control node.");

        finalizedElementToActivityNode.put(finalizedElement, node);
    }

    /**
     * Returns {@code true} if the given UML element is a finalized element, {@code false} otherwise.
     *
     * @param umlElement The UML element.
     * @return {@code true} if the given UML element is a finalized element, {@code false} otherwise.
     */
    private boolean isFinalizedUmlElement(RedefinableElement umlElement) {
        return finalizedElementToActivityNode.containsKey(umlElement);
    }

    /**
     * Returns the original UML element for which the given finalized UML element was created, or {@code null} if no
     * such element exists or if the given UML element is not a finalized element.
     *
     * @param umlElement The UML element in the synthesized activity.
     * @return The related original UML element, or {@code null} if no such UML element exists or if the given UML
     *     element is not a finalized element.
     */
    public RedefinableElement getOriginalUmlElementForFinalizedElement(RedefinableElement umlElement) {
        // Precondition check.
        Verify.verify(belongsToSynthesizedActivity(umlElement),
                String.format("UML element '%s' does not belong to the synthesized activity.", umlElement.getName()));

        ActivityNode node = finalizedElementToActivityNode.get(umlElement);
        return (node == null) ? null : getUmlElement(node);
    }

    /**
     * Returns the non-finalized activity node corresponding to the given finalized UML element.
     *
     * @param umlElement The finalized UML element.
     * @return The corresponding activity node.
     */
    private ActivityNode getActivityNode(RedefinableElement umlElement) {
        Verify.verify(isFinalizedUmlElement(umlElement),
                String.format("Element '%s' is not a finalized element.", umlElement.getName()));
        ActivityNode node = finalizedElementToActivityNode.get(umlElement);
        Verify.verifyNotNull(node, String.format(
                "Element '%s' does not have a corresponding non-finalized activity node.", umlElement.getName()));
        return node;
    }

    /**
     * Returns {@code true} if the finalized UML element contained in the given event trace info is related to an
     * original CIF start-only event or if it is related to a merged pattern and it is related to a current CIF start
     * event; {@code false} otherwise.
     *
     * @param finalizedEventInfo The event trace info corresponding to the finalized UML element.
     * @return {@code true} if the given UML element is related to an original CIF start-only event or if it is related
     *     to a merged pattern and it is related to a current CIF start event, {@code false} otherwise.
     */
    private boolean isRelatedToStartOfOriginalElement(EventTraceInfo finalizedEventInfo) {
        RedefinableElement finalizedUmlElement = finalizedEventInfo.getUmlElement();
        Verify.verify(isFinalizedUmlElement(finalizedUmlElement),
                String.format("Element '%s' is not a finalized UML element.", finalizedUmlElement.getName()));
        // This handles three cases: when a non-atomic pattern is not merged, it links back to the original CIF event
        // and it is a start-only event; when a non-atomic pattern is merged, it links to an original complete CIF event
        // while the current CIF event is a start-only event; when it is an atomic opaque behavior, it results in a
        // complete original CIF event and a complete current CIF event. These last two cases can be combined, checking
        // that the original CIF event is complete and the current CIF event is a start event (i.e. start-only
        // or complete).
        return isRelatedToOriginalStartOnlyEvent(finalizedUmlElement)
                || (isRelatedToOriginalCompleteEvent(finalizedUmlElement) && finalizedEventInfo.isStartEvent());
    }

    /**
     * Returns {@code true} if the finalized UML element contained in the given event trace info is related to an
     * original CIF end-only event or if it is related to a merged pattern and it is related to a current CIF end-only
     * event; {@code false} otherwise.
     *
     * @param finalizedEventInfo The event trace info corresponding to the finalized UML element.
     * @return {@code true} if the given UML element is related to an original CIF end-only event or if it is related to
     *     a merged pattern and it is related to a current CIF end-only event, {@code false} otherwise.
     */
    private boolean isRelatedToEndOnlyOfOriginalElement(EventTraceInfo finalizedEventInfo) {
        RedefinableElement finalizedUmlElement = finalizedEventInfo.getUmlElement();
        Verify.verify(isFinalizedUmlElement(finalizedUmlElement),
                String.format("Element '%s' is not a finalized UML element.", finalizedUmlElement.getName()));
        // This handles two cases: when a non-atomic pattern is not merged, it links back to the original CIF event and
        // it is an end-only event; when a non-atomic pattern is merged, it links to an original complete CIF event
        // while the current CIF event is an end-only event.
        return isRelatedToOriginalEndOnlyEvent(finalizedUmlElement)
                || (isRelatedToOriginalCompleteEvent(finalizedUmlElement) && finalizedEventInfo.isEndOnlyEvent());
    }

    /**
     * Returns {@code true} if the given CIF event has been created for a finalized UML element during the guard
     * computation or language equivalence check phase, which corresponds to a CIF event created for the synthesis phase
     * that represents an end-only event.
     *
     * @param cifEvent The CIF event.
     * @param purpose The translation purpose.
     * @return {@code true} if the CIF event corresponds to an original end-only event, {@code false} otherwise.
     */
    public boolean isRelatedToEndOnlyOfOriginalElement(Event cifEvent, UmlToCifTranslationPurpose purpose) {
        // Precondition check.
        Verify.verify(purpose != UmlToCifTranslationPurpose.SYNTHESIS,
                "Reference to original UML element is undefined for synthesis translation.");

        // Check if the event is related to the end-only of an original element.
        EventTraceInfo finalizedEventInfo = cifEventTraceInfo.get(cifEvent);
        Verify.verifyNotNull(finalizedEventInfo, String.format(
                "Event '%s' does not have any tracing info referring to the finalized UML model.", cifEvent.getName()));
        return isRelatedToEndOnlyOfOriginalElement(finalizedEventInfo);
    }

    /**
     * Returns {@code true} if the finalized UML element is related to a start-only original CIF event.
     *
     * @param finalizedUmlElement The finalized UML element.
     * @return {@code true} if the finalized UML element is related to a start-only original CIF event, {@code false}
     *     otherwise.
     */
    private boolean isRelatedToOriginalStartOnlyEvent(RedefinableElement finalizedUmlElement) {
        Verify.verify(isFinalizedUmlElement(finalizedUmlElement),
                String.format("Element '%s' is not a finalized element.", finalizedUmlElement.getName()));
        ActivityNode node = getActivityNode(finalizedUmlElement);
        return isStartOnlyAction(node);
    }

    /**
     * Returns {@code true} if the finalized UML element is related to an end-only original CIF event.
     *
     * @param finalizedUmlElement The finalized UML element.
     * @return {@code true} if the finalized UML element is related to an end-only original CIF event, {@code false}
     *     otherwise.
     */
    public boolean isRelatedToOriginalEndOnlyEvent(RedefinableElement finalizedUmlElement) {
        Verify.verify(isFinalizedUmlElement(finalizedUmlElement),
                String.format("Element '%s' is not a finalized element.", finalizedUmlElement.getName()));
        ActivityNode node = getActivityNode(finalizedUmlElement);
        return isEndOnlyAction(node);
    }

    /**
     * Returns {@code true} if the finalized UML element is related to a complete (both start and end) original CIF
     * event.
     *
     * @param finalizedUmlElement The finalized UML element.
     * @return {@code true} if the finalized UML element is related to a complete (both start and end) original CIF
     *     event, {@code false} otherwise.
     */
    private boolean isRelatedToOriginalCompleteEvent(RedefinableElement finalizedUmlElement) {
        Verify.verify(isFinalizedUmlElement(finalizedUmlElement),
                String.format("Element '%s' is not a finalized element.", finalizedUmlElement.getName()));
        ActivityNode node = getActivityNode(finalizedUmlElement);
        return isCompleteAction(node);
    }

    /**
     * Returns {@code true} if the given CIF event has been created for a finalized UML element during the guard
     * computation or language equivalence check phase, which corresponds to a CIF event created for the synthesis phase
     * that represents the start event of an original SynthML action (UML opaque behavior, UML opaque action or UML call
     * behavior action).
     *
     * @param cifEvent The CIF event.
     * @param purpose The translation purpose.
     * @return {@code true} if the CIF event corresponds to the start of an original opaque behavior, opaque action or
     *     call behavior action; {@code false} otherwise.
     */
    public boolean isStartOfOriginalAction(Event cifEvent, UmlToCifTranslationPurpose purpose) {
        // Precondition check.
        Verify.verify(purpose != UmlToCifTranslationPurpose.SYNTHESIS,
                "Reference to original UML element is undefined for synthesis translation.");

        // Check if the event is related to the start of an original opaque behavior.
        EventTraceInfo finalizedEventInfo = cifEventTraceInfo.get(cifEvent);
        Verify.verifyNotNull(finalizedEventInfo, String.format(
                "Event '%s' does not have any tracing info referring to the finalized UML model.", cifEvent.getName()));
        RedefinableElement finalizedUmlElement = finalizedEventInfo.getUmlElement();
        RedefinableElement originalUmlElement = getOriginalUmlElementForFinalizedElement(finalizedUmlElement);
        return (originalUmlElement instanceof OpaqueBehavior || originalUmlElement instanceof OpaqueAction
                || originalUmlElement instanceof CallBehaviorAction)
                && isRelatedToStartOfOriginalElement(finalizedEventInfo);
    }

    /**
     * Returns {@code true} if the given CIF event has been created for a finalized UML element during the guard
     * computation or language equivalence check phase, which corresponds to a start-only Petri net transition.
     *
     * @param cifEvent The CIF event.
     * @param purpose The translation purpose.
     * @return {@code true} if the CIF event corresponds to the start of a start-only transition; {@code false}
     *     otherwise.
     */
    public boolean isRelatedToStartOnlyTransition(Event cifEvent, UmlToCifTranslationPurpose purpose) {
        // Precondition check.
        Verify.verify(purpose != UmlToCifTranslationPurpose.SYNTHESIS,
                "Reference to original UML element is undefined for synthesis translation.");

        // Check if the event is related to the start-only transition.
        EventTraceInfo finalizedEventInfo = cifEventTraceInfo.get(cifEvent);
        Verify.verifyNotNull(finalizedEventInfo, String.format(
                "Event '%s' does not have any tracing info referring to the finalized UML model.", cifEvent.getName()));
        Verify.verify(finalizedEventInfo.getTranslationPurpose() == purpose,
                String.format("Event '%s' is created for '%s' purpose, not for '%s' purpose.", cifEvent.getName(),
                        finalizedEventInfo.getTranslationPurpose(), purpose));
        RedefinableElement finalizedUmlElement = finalizedEventInfo.getUmlElement();
        Verify.verify(finalizedUmlElement != null, String.format(
                "CIF event '%s' does not have any finalized UML element associated with it.", cifEvent.getName()));
        return isStartOnlyAction(getActivityNode(finalizedUmlElement));
    }

    /**
     * Returns {@code true} if the given CIF event has been created for a finalized UML element during the guard
     * computation or language equivalence check phase, which corresponds to an end-only Petri net transition.
     *
     * @param cifEvent The CIF event.
     * @param purpose The translation purpose.
     * @return {@code true} if the CIF event corresponds to the start of a end-only transition; {@code false} otherwise.
     */
    public boolean isRelatedToEndOnlyTransition(Event cifEvent, UmlToCifTranslationPurpose purpose) {
        // Precondition check.
        Verify.verify(purpose != UmlToCifTranslationPurpose.SYNTHESIS,
                "Reference to original UML element is undefined for synthesis translation.");

        // Check if the event is related to the end-only transition.
        EventTraceInfo finalizedEventInfo = cifEventTraceInfo.get(cifEvent);
        Verify.verifyNotNull(finalizedEventInfo, String.format(
                "Event '%s' does not have any tracing info referring to the finalized UML model.", cifEvent.getName()));
        Verify.verify(finalizedEventInfo.getTranslationPurpose() == purpose,
                String.format("Event '%s' is created for '%s' purpose, not for '%s' purpose.", cifEvent.getName(),
                        finalizedEventInfo.getTranslationPurpose(), purpose));
        RedefinableElement finalizedUmlElement = finalizedEventInfo.getUmlElement();
        Verify.verify(finalizedUmlElement != null, String.format(
                "CIF event '%s' does not have any finalized UML element associated with it.", cifEvent.getName()));
        return isEndOnlyAction(getActivityNode(finalizedUmlElement));
    }

    /**
     * Gives the list of CIF start events created for any finalized UML element during the guard computation or language
     * equivalence check phase, that corresponds to the given original UML element.
     *
     * @param originalUmlElement The non-{@code null} original UML element.
     * @param purpose The translation purpose.
     * @return The list of CIF start events of finalized UML elements corresponding to the given original UML element.
     */
    public List<Event> getFinalizedElementStartEventsForOriginalElement(RedefinableElement originalUmlElement,
            UmlToCifTranslationPurpose purpose)
    {
        // Precondition check.
        Verify.verify(purpose != UmlToCifTranslationPurpose.SYNTHESIS,
                "Reference to original UML element is undefined for synthesis translation.");
        Verify.verify(isOriginalUmlElement(originalUmlElement),
                "The given UML element is not an original UML element.");

        // Return the list of CIF events whose translation purpose is the given one, whose original UML element is equal
        // to the given one, and is related to the start of an original element.
        return cifEventTraceInfo.entrySet().stream().filter(e ->
        // Filter to only events with given translation purpose.
        e.getValue().getTranslationPurpose().equals(purpose)
                // Filter to only redefinable elements (avoid 'null' for control nodes).
                && getOriginalUmlElementForFinalizedElement(
                        e.getValue().getUmlElement()) instanceof RedefinableElement umlElement
                // Filter to only UML elements that are equal to the original UML element.
                && umlElement.equals(originalUmlElement)
                // Filter to only CIF events related to the start of an original element.
                && isRelatedToStartOfOriginalElement(e.getValue()))
                // Collect the CIF events.
                .map(Map.Entry::getKey).toList();
    }

    /**
     * Gives the list of CIF end-only events created for any finalized UML element during the guard computation or
     * language equivalence check phase, that corresponds to the given original UML element.
     *
     * @param originalUmlElement The non-{@code null} original UML element.
     * @param purpose The translation purpose.
     * @return The list of CIF end-only events of finalized UML elements corresponding to the given original UML
     *     element.
     */
    private List<Event> getFinalizedElementEndOnlyEventsForOriginalElement(RedefinableElement originalUmlElement,
            UmlToCifTranslationPurpose purpose)
    {
        // Precondition check.
        Verify.verify(purpose != UmlToCifTranslationPurpose.SYNTHESIS,
                "Reference to original UML element is undefined for synthesis translation.");
        Verify.verify(isOriginalUmlElement(originalUmlElement),
                "The given UML element is not an original UML element.");

        // Return the list of CIF events whose translation purpose is the given one, whose original UML element is equal
        // to the given one, and is related to the end-only of an original element.
        return cifEventTraceInfo.entrySet().stream().filter(e ->
        // Filter to only events with given translation purpose.
        e.getValue().getTranslationPurpose().equals(purpose)
                // Filter to only redefinable elements (avoid 'null' for control nodes).
                && getOriginalUmlElementForFinalizedElement(
                        e.getValue().getUmlElement()) instanceof RedefinableElement umlElement
                // Filter to only UML elements that are equal to the original UML element.
                && umlElement.equals(originalUmlElement)
                // Filter to only CIF events related to the end-only of an original element.
                && isRelatedToEndOnlyOfOriginalElement(e.getValue()))
                // Collect the CIF events.
                .map(Map.Entry::getKey).toList();
    }

    /**
     * Return {@code true} if the given activity node can be traced to a control node contained in (another, not the
     * synthesized) concrete activity. Note that it returns {@code false} if the traced UML element is {@code null},
     * since it is assumed that the given activity node is a new UML element created purposely for the synthesized
     * activity.
     *
     * @param node The activity node.
     * @return {@code true} if the given activity node can be traced to a concrete activity's control node;
     *     {@code false} otherwise.
     */
    public boolean isRelatedToControlNodeOfCalledActivity(ActivityNode node) {
        RedefinableElement originalUmlElement = getOriginalUmlElementForSynthesizedActivityNode(node);
        return originalUmlElement instanceof ControlNode;
    }

    /**
     * Returns, for the given CIF event, the corresponding UML element of an existing concrete activity. If the CIF
     * event does not correspond to a UML element of an existing concrete activity, {@code null} is returned instead.
     * This method does not support 'interface' translation purpose, and thus throws an error.
     *
     * @param cifEvent The CIF event.
     * @param purpose The translation purpose.
     * @return The UML element, or {@code null}.
     */
    public RedefinableElement getExistingConcreteActivityElement(Event cifEvent, UmlToCifTranslationPurpose purpose) {
        // Interface activities are currently not supported, since the concept of 'existing concrete activity' does not
        // apply in this case.
        if (purpose == UmlToCifTranslationPurpose.INTERFACE) {
            throw new IllegalArgumentException("Unexpected 'interface' translation purpose.");
        }

        // Get the event trace information for the CIF event. If there is none, the CIF event does not trace back to
        // a UML element of an existing concrete activity.
        EventTraceInfo eventInfo = cifEventTraceInfo.get(cifEvent);
        if (eventInfo == null) {
            return null;
        }

        // Get the original UML element belonging to the CIF event. For the synthesis purpose, it is by definition an
        // original UML element. For the later purposes, we get the original UML element from the current UML element.
        RedefinableElement umlElement = switch (purpose) {
            case SYNTHESIS -> eventInfo.getUmlElement();
            case GUARD_COMPUTATION, LANGUAGE_EQUIVALENCE -> getOriginalUmlElementForFinalizedElement(
                    eventInfo.getUmlElement());
            default -> throw new IllegalArgumentException("Unexpected translation purpose: " + purpose);
        };

        // Check that the CIF event traces back to an original UML element, and that this UML element belongs to a
        // concrete activity.
        if (umlElement != null && belongsToExistingConcreteActivity(umlElement)) {
            return umlElement;
        } else {
            return null;
        }
    }

    /**
     * Checks whether the given non-{@code null} UML element belongs to an existing concrete UML activity.
     *
     * @param umlElement The non-{@code null} UML element to check.
     * @return {@code true} if the given UML element belongs to an existing concrete UML activity, {@code false}
     *     otherwise.
     */
    public boolean belongsToExistingConcreteActivity(RedefinableElement umlElement) {
        Verify.verifyNotNull(umlElement, "Element cannot be 'null'.");

        // Get the UML class that contains the to-be-synthesized activity.
        org.eclipse.uml2.uml.Class clazz = (org.eclipse.uml2.uml.Class)activity.eContainer();

        // Find the concrete activities in the class and check whether the UML element is contained in any of them.
        Set<Activity> concreteActivities = clazz.getOwnedBehaviors().stream()
                .filter(b -> b instanceof Activity act && !act.isAbstract() && !act.equals(activity))
                .map(Activity.class::cast).collect(Collectors.toSet());
        return concreteActivities.contains(umlElement.eContainer());
    }

    /**
     * Returns {@code true} if the CIF event was created for any node of an existing concrete activity.
     *
     * @param cifEvent The event to check.
     * @param purpose The translation purpose.
     * @return {@code true} if the CIF event corresponds to any node of an existing concrete activity; {@code false}
     *     otherwise.
     */
    public boolean representsExistingConcreteActivityNode(Event cifEvent, UmlToCifTranslationPurpose purpose) {
        RedefinableElement umlElement = getExistingConcreteActivityElement(cifEvent, purpose);
        return umlElement != null;
    }

    /**
     * Returns {@code true} if the CIF event was created for an existing concrete activity's initial node.
     *
     * @param cifEvent The event to check.
     * @param purpose The translation purpose.
     * @return {@code true} if the CIF event corresponds to an initial node of an existing concrete activity;
     *     {@code false} otherwise.
     */
    public boolean representsExistingConcreteActivityInitialNode(Event cifEvent, UmlToCifTranslationPurpose purpose) {
        RedefinableElement umlElement = getExistingConcreteActivityElement(cifEvent, purpose);
        return umlElement instanceof InitialNode;
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Section dealing with language equivalence check preparation.
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Returns the set of internal events for the given translation purpose.
     *
     * @param purpose The translation purpose.
     * @return The internal events set.
     */
    public Set<Event> getInternalEvents(UmlToCifTranslationPurpose purpose) {
        return cifEventTraceInfo.entrySet().stream()
                .filter(e -> e.getValue().getTranslationPurpose().equals(purpose) && e.getValue().isInternal())
                .map(e -> e.getKey()).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Returns the set of external events for the given translation purpose.
     *
     * @param purpose The translation purpose.
     * @return The external events set.
     */
    public Set<Event> getExternalEvents(UmlToCifTranslationPurpose purpose) {
        return getExternalEventsMap(purpose).keySet();
    }

    /**
     * Returns the set of events related to any concrete activity's restored decision/merge nodes.
     *
     * @return The restored nodes' event set.
     */
    public Set<Event> getRestoredDecisionMergeNodeEvents() {
        return ImmutableSet.copyOf(restoredDecisionMergeNodeEvents);
    }

    /**
     * Returns the map from external events to their event tracing info for the given translation purpose.
     *
     * @param purpose The translation purpose.
     * @return The map from external events to their event tracing info.
     */
    public Map<Event, EventTraceInfo> getExternalEventsMap(UmlToCifTranslationPurpose purpose) {
        // Create a map for the external CIF events and their event trace info.
        Map<Event, EventTraceInfo> externalEventsMap = cifEventTraceInfo.entrySet().stream()
                .filter(e -> e.getValue().getTranslationPurpose().equals(purpose) && e.getValue().isExternal())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (x, y) -> y, LinkedHashMap::new));

        if (purpose == UmlToCifTranslationPurpose.SYNTHESIS) {
            // Update the external synthesis events map to contain the original events for the atomic non-deterministic
            // opaque behaviors that got merged.
            for (Entry<Event, Map<Event, EventTraceInfo>> newStartAndOldEvents: atomicNonDeterministicEventTraceInfoMap
                    .entrySet())
            {
                Event startEvent = newStartAndOldEvents.getKey();
                Map<Event, EventTraceInfo> oldEventInfosMap = newStartAndOldEvents.getValue();

                // Find the start event of the atomic non-deterministic events.
                EventTraceInfo startEventInfo = externalEventsMap.get(startEvent);
                Verify.verifyNotNull(startEventInfo,
                        String.format("Start event '%s' is not contained in the external synthesis event map.",
                                startEvent.getName()));

                // Remove the entry related to the start event and add all the old events and event trace infos.
                externalEventsMap.remove(startEvent);
                externalEventsMap.putAll(oldEventInfosMap);
            }
        }

        return externalEventsMap;
    }

    /**
     * Return {@code true} if the two given event trace infos are equivalent. The equivalence is based on all event
     * trace info fields (excluding the translation purpose) and whether the event trace infos refer to the same
     * original UML element. Note that the synthesis event trace info already refers to the original UML element and
     * attributes; the method traces back the original attributes of the language equivalence event trace info, and
     * compares them to the synthesis event info ones.
     *
     * @param synthesisEventInfo The event trace info linked to a synthesis CIF event.
     * @param languageEqEventInfo The event trace info linked to a language equivalence CIF event.
     * @return {@code true} if the given event trace infos are equivalent; {@code false} otherwise.
     */
    public boolean areEquivalentEvents(EventTraceInfo synthesisEventInfo, EventTraceInfo languageEqEventInfo) {
        // Sanity checks.
        Verify.verify(synthesisEventInfo.getTranslationPurpose() == UmlToCifTranslationPurpose.SYNTHESIS,
                "The input event trace info must be related to a synthesis CIF event.");
        Verify.verify(languageEqEventInfo.getTranslationPurpose() == UmlToCifTranslationPurpose.LANGUAGE_EQUIVALENCE,
                "The input event trace info must be related to a language equivalence CIF event.");
        Verify.verify(synthesisEventInfo.getUmlElement() != null,
                "The synthesis CIF event refers to a 'null' UML element."); // To be removed for vertical scaling.

        // Get the attributes of the language equivalence event trace info.
        RedefinableElement languageEqOriginalUmlElement = languageEqEventInfo.getUmlElement();
        boolean isLanguageEqStartEvent = languageEqEventInfo.isStartEvent();
        boolean isLanguageEqEndEvent = languageEqEventInfo.isEndEvent();
        Integer languageEqEffectIdx = languageEqEventInfo.getEffectIdx();

        // Trace to the Petri net transition.
        TransitionTraceInfo transitionInfo = getTransitionTraceInfo(getActivityNode(languageEqOriginalUmlElement));
        Verify.verifyNotNull(transitionInfo,
                String.format("The transition tracing information related to element '%s' is 'null'.",
                        languageEqOriginalUmlElement.getName()));

        // Consider the original UML element.
        languageEqOriginalUmlElement = getOriginalUmlElementForFinalizedElement(languageEqOriginalUmlElement);
        Verify.verifyNotNull(languageEqOriginalUmlElement,
                String.format("The original UML element related to element '%s' is 'null'.",
                        languageEqEventInfo.getUmlElement().getName()));

        // If the language equivalence CIF event does not refer to a concrete activity's node and looks like it is part
        // of a non-merged pattern, trace back the event to its related synthesis event info, to see what it originally
        // represented, to allow for proper comparison against the synthesis CIF events, which are already original.
        //
        // Only if the language equivalence CIF event is non-atomic or deterministic, trace it back and update the
        // attributes. This avoids tracing back for the events related to atomic non-deterministic original opaque
        // behaviors, for which the synthesis CIF events have been removed from the synthesis chain before the Petri
        // net synthesis, and can thus not be directly traced back. That is, the synthesis CIF end events of atomic
        // non-deterministic opaque behaviors were removed during the event-based projection, and the info of the
        // synthesis CIF start event got updated to represent the combined start and end events. Since we can't trace
        // the atomic non-deterministic language equivalence CIF events back in the same way as we do for non-atomic
        // and determinstic ones, we simply keep using the language equivalence event CIF event info. This is allowed,
        // since atomic non-deterministic patterns are always merged back. They may look like parts of a non-merged
        // pattern from the tracing information, but they are not.
        //
        // To summarize, these are the cases, given the tracing information available at the time of the language
        // equivalence check:
        //
        // @formatter:off
        // Case                 Event info (synthesis) Transition info                     Event info (language equiv.)
        // -------------------- ---------------------- ----------------------------------- ----------------------------
        // Atomic non-det start start + end            Single event (looks non-merged)     start     (no need to trace)
        // Atomic non-det end   (merged into start)    (n/a)                               end       (no need to trace)
        // Non-atomic start     start                  Merged (traces to multiple events)  start     (no need to trace)
        // Non-atomic end       end                    Merged (traces to multiple events)  end       (no need to trace)
        // Non-atomic start     start                  Non-merged (traces to single event) start + end  (need to trace)
        // Non-atomic end       end                    Non-merged (traces to single event) start + end  (need to trace)
        // @formatter:on
        if (!belongsToExistingConcreteActivity(languageEqOriginalUmlElement) && !transitionInfo.isMergedTransition()
                && (!PokaYokeUmlProfileUtil.isAtomic(languageEqOriginalUmlElement)
                        || PokaYokeUmlProfileUtil.isDeterministic(languageEqOriginalUmlElement)))
        {
            Event languageEqSynthesisEvent = transitionInfo.getSingleCifEvent();
            EventTraceInfo thatSynthesisEventInfo = getEventTraceInfo(languageEqSynthesisEvent);
            isLanguageEqStartEvent = thatSynthesisEventInfo.isStartEvent();
            isLanguageEqEndEvent = thatSynthesisEventInfo.isEndEvent();
            languageEqEffectIdx = thatSynthesisEventInfo.getEffectIdx();
        }

        // Compare the UML elements and the attributes.
        return synthesisEventInfo.getUmlElement().equals(languageEqOriginalUmlElement)
                && synthesisEventInfo.isStartEvent() == isLanguageEqStartEvent
                && synthesisEventInfo.isEndEvent() == isLanguageEqEndEvent
                && Objects.equals(synthesisEventInfo.getEffectIdx(), languageEqEffectIdx);
    }

    /**
     * Pair the CIF external events generated for the synthesis phase and the CIF external events generated for the
     * language equivalence phase, when they are equivalent.
     *
     * @return The set of pairs of list of paired events.
     */
    public Set<Pair<List<Event>, List<Event>>> getLanguageEqEventsPaired() {
        // Initialize set of paired events. This set contains 1-to-many pairs, each composed of a single synthesis CIF
        // event and one or more language equivalence CIF events. One single synthesis event can generate multiple
        // language equivalence events: for instance, let us consider an atomic deterministic opaque behavior. For the
        // synthesis purpose, the opaque behavior is translated as a single event; then, it can be used multiple times
        // in the synthesized CIF model and hence in the synthesized activity, where it is translated as a call
        // behavior. Each call behavior generates a single language equivalence CIF event, but they are all related to
        // the same synthesis event (and thus its corresponding the opaque behavior). Note that each language
        // equivalence CIF event can be related only to one synthesis event. The pairs use a list of events for the
        // synthesis part for compatibility with the language equivalence checker methods.
        Set<Pair<List<Event>, List<Event>>> pairedEvents = new LinkedHashSet<>();

        // Get the map for the external synthesis CIF events and their event trace info.
        Map<Event, EventTraceInfo> externalSynthesisEventsMap = getExternalEventsMap(
                UmlToCifTranslationPurpose.SYNTHESIS);

        // Get the map for the external language equivalence CIF events and their event trace info.
        Map<Event, EventTraceInfo> externalLanguageEqEventsMap = getExternalEventsMap(
                UmlToCifTranslationPurpose.LANGUAGE_EQUIVALENCE);

        // Pair the language equivalence events with the synthesis events. Check that all language equivalence events
        // are paired. Note that there can be synthesis events that are not paired, because they are forbidden (e.g. by
        // occurrence constraints) and they will not have a related language equivalence event. That is, during the
        // language equivalence phase, opaque behaviors are not translated; only called opaque behavior behaviors and
        // non-merged opaque behaviors get translated.
        Set<Event> usedLanguageEqEvents = new LinkedHashSet<>();

        for (Entry<Event, EventTraceInfo> entrySynth: externalSynthesisEventsMap.entrySet()) {
            EventTraceInfo synthesisEventInfo = entrySynth.getValue();

            List<Event> equivalentEvents = new ArrayList<>();

            for (Entry<Event, EventTraceInfo> entryLanguage: externalLanguageEqEventsMap.entrySet()) {
                EventTraceInfo languageUmlElementInfo = entryLanguage.getValue();

                // Store the equivalent events.
                if (areEquivalentEvents(synthesisEventInfo, languageUmlElementInfo)) {
                    equivalentEvents.add(entryLanguage.getKey());
                    usedLanguageEqEvents.add(entryLanguage.getKey());
                }
            }

            if (!equivalentEvents.isEmpty()) {
                pairedEvents.add(new Pair<>(List.of(entrySynth.getKey()), equivalentEvents));
            }
        }

        // Sanity check: all external CIF events generated for the language equivalence check should be paired with an
        // event from the synthesis phase.
        Verify.verify(usedLanguageEqEvents.equals(externalLanguageEqEventsMap.keySet()),
                String.format("Found unpaired external events '%s' in the language equivalence CIF model.",
                        Sets.difference(externalLanguageEqEventsMap.keySet(), usedLanguageEqEvents).stream()
                                .map(e -> e.getName()).toList()));

        return pairedEvents;
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Section dealing with interface activities.
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Returns {@code true} if the underlying activity associated with this instance of the synthesis tracker is an
     * interface activity, {@code false} otherwise.
     *
     * @return {@code true} if the activity is an interface activity, {@code false} otherwise.
     */
    public boolean isInterfaceActivity() {
        return PokaYokeUmlProfileUtil.isInterface(activity);
    }
}
