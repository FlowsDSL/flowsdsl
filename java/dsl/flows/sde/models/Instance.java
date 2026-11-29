// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

package dsl.flows.sde.models;

import dsl.flows.sde.models.types.TypeReference;
import dsl.flows.sde.parser.SourceFilenameAndLocationRange;

import java.util.*;

public class Instance {
    public static final String ETHERNET = "Ethernet";

    public final SourceFilenameAndLocationRange locationRange;
    public final String transformName;
    public final Map<String, Long> parameters;
    public final ArrayList<Connection> connectionsWithInstanceAsDestination = new ArrayList<>();
    public final LinkedList<Connection> connectionsWithInstanceAsSource = new LinkedList<>();
    public final TreeSet<String> outputEndpoints = new TreeSet<>();
    public final TreeSet<String> inputEndpoints = new TreeSet<>();
    public Transform resolvedTransform;
    public Integer toCoreDestinationIndex;
    public TypeReference inferredQueuePortGroupType;
    public TypeReference inferredReadRequestType;
    public TypeReference inferredReadResponseType;
    public TypeReference inferredWriteRequestType;
    public TypeReference inferredRAMValueType;
    public Integer inferredAddressWidth;

    public Instance(SourceFilenameAndLocationRange locationRange, String transformName, Map<String, Long> parameters) {
        this.locationRange = locationRange;
        this.transformName = transformName;
        this.parameters = parameters;
    }
}
