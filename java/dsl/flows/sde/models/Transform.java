// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

package dsl.flows.sde.models;

import dsl.flows.sde.parser.SourceFilenameAndLocationRange;
import dsl.flows.sde.models.statements.*;
import dsl.flows.sde.models.types.Type;
import dsl.flows.sde.models.types.TypeReference;

import java.util.LinkedList;
import java.util.List;

public class Transform {
    public static final String QUEUE = "Queue";
    public static final String RAM = "RandomAccessMemory";
    public static final String HBM_CHANNEL = "HBMChannel";

    public final SourceFilenameAndLocationRange locationRange;
    public final List<PortGroup> portGroups;
    public final Port errorPort;
    public final StatementBlock body;
    public final StatementStep entry;
    public final IdGenerator idGenerator;
    public LinkedList<StatementStep> regions = new LinkedList<>();
    public LinkedList<StatementIfWhile> ifWhiles = new LinkedList<>();
    public LinkedList<VariableOrPort> variablesOrPorts = new LinkedList<>();
    public TypeReference stateTypeReference;
    public TypeReference inputsTypeReference;
    public TypeReference stateAndInputsTypeReference;
    public boolean isInstantiated;

    public Transform(SourceFilenameAndLocationRange locationRange, List<PortGroup> portGroups,
                     StatementBlock body, Type errorPortType, IdGenerator idGenerator) {
        this.locationRange = locationRange;
        this.portGroups = portGroups;
        this.body = body;
        this.idGenerator = idGenerator;
        if (body != null) {
            entry = new StatementStep(new SourceFilenameAndLocationRange(locationRange.filename, locationRange.start,
                    locationRange.start), null, idGenerator.generateId());
            regions.add(entry);
        } else {
            entry = null;
        }
        if (errorPortType != null) {
            errorPort = new Port(locationRange, "Error", new TypeReference(locationRange, "Bit", errorPortType, null),
                    PortDirection.Output, idGenerator.generateId());
            PortGroup portGroup = new PortGroup(locationRange, "Error",
                    new TypeReference(locationRange, "Bit", errorPortType, null));
            portGroup.connectionKind = Connection.Kind.Wire;
            portGroup.portA = errorPort;
            portGroups.add(portGroup);
        } else {
            errorPort = null;
        }
    }

    public PortGroup findPortGroup(String name) {
        for (PortGroup entry : portGroups) {
            if (entry.name.equals(name)) {
                return entry;
            }
        }
        return null;
    }

    public Port findPort(String name) {
        for (PortGroup entry : portGroups) {
            if (entry.portA != null && entry.portA.name.equals(name)) {
                return entry.portA;
            }
            if (entry.portB != null && entry.portB.name.equals(name)) {
                return entry.portB;
            }
        }
        return null;
    }
}
