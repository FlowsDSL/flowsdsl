// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Flows author <flows.dsl@proton.me>

package dsl.flows.sde.compiler;

import dsl.flows.sde.models.types.*;
import dsl.flows.sde.parser.SourceFilenameAndLocationRange;
import dsl.flows.sde.models.*;
import dsl.flows.sde.models.expressions.*;
import dsl.flows.sde.models.statements.*;
import dsl.flows.sde.models.terminals.*;

import java.util.*;

public class Compiler {
    public final CompilationElements compilationElements;
    public final CompilationErrorList compilationErrorList;

    public Compiler(CompilationElements compilationElements) {
        this.compilationElements = compilationElements;
        compilationErrorList = new CompilationErrorList();
    }

    public static void resolveTypeReference(CompilationElements compilationElements,
                                            CompilationErrorList compilationErrorList, TypeReference typeReference) {
        typeReference.resolvedType = compilationElements.types.get(typeReference.name);
        if (typeReference.resolvedType == null) {
            compilationErrorList.addError("Missing type '" + typeReference.name + "'", typeReference.locationRange);
        }
    }

    private void resolveInstance(Connection.Endpoint endpoint) {
        endpoint.resolvedInstance = compilationElements.systemArchitecture.instances.get(endpoint.instanceName);
        if (endpoint.resolvedInstance == null) {
            compilationErrorList.addError("Instance '" + endpoint.instanceName + "' doesn't exist",
                    endpoint.locationRange);
        }
    }

    private void resolveEndpoint(Connection.Endpoint endpoint) {
        if (endpoint.resolvedInstance == compilationElements.systemArchitecture.hostMessageRouter) {
            return;
        }
        PortGroup result = endpoint.resolvedInstance.resolvedTransform.findPortGroup(endpoint.portGroupName);
        if (result == null) {
            compilationErrorList.addError("Port group '" + endpoint.portGroupName + "' doesn't exist",
                    endpoint.locationRange);
            return;
        }
        endpoint.resolvedPortGroup = result;
    }

    public void compile() throws IllegalAccessException {
        if (compilationElements.systemArchitecture == null) {
            compilationErrorList.addError("Please provide system block", null);
            return;
        }
        addImplicitTransforms();
        for (Instance instance : compilationElements.systemArchitecture.instances.values()) {
            resolveTransform(instance);
        }
        resolveTypeDefinitions();
        for (Transform transform : compilationElements.transforms.values()) {
            for (PortGroup entry : transform.portGroups) {
                if (entry.typeReference != null) {
                    resolveTypeReference(compilationElements, compilationErrorList, entry.typeReference);
                }
            }
        }
        resolveEndpoints();
        TypeSorterAndSizer typeSorterAndSizer = new TypeSorterAndSizer(compilationErrorList);
        sizeAndSortDeclaredTypes(typeSorterAndSizer);
        for (Connection connection : compilationElements.systemArchitecture.connections) {
            if (connection.source.resolvedPortGroup != null &&
                    connection.source.resolvedPortGroup.nonBlankTypeReference != null) {
                compilationElements.addOneOfWrapper(connection.source.resolvedPortGroup.portA.typeReference,
                        connection.source.resolvedPortGroup.nonBlankTypeReference);
            }
        }
        for (Map.Entry<String, Transform> transformEntry : compilationElements.transforms.entrySet()) {
            Transform transform = transformEntry.getValue();
            if (transform.body != null) {
                new NameAndTypeResolver(compilationElements, compilationErrorList,
                        transform).resolveNamesAndTypeReferences(transform.body);
                addImplicitVariablesForMacros(transform);
                MacroReplacer.replaceMacros(transform.body, transform, compilationElements.BIT_TYPE,
                        compilationElements.BLANK_TYPE);
                Statement exitStatement = new SuccessorAndPredecessorListBuilder(transform,
                        compilationErrorList).buildSuccessorAndPredecessorLists();
                if (exitStatement != null) {
                    compilationErrorList.addError(
                            "Control reaches the end of transform body after this statement, this is not allowed",
                            exitStatement.locationRange);
                } else {
                    for (StatementStep region : transform.regions) {
                        compileTransformRegion(region, transform);
                    }
                }
                createStateAndInputTypes(transform, transformEntry.getKey(), typeSorterAndSizer);
            }
            if (!(transform.stateAndInputsTypeReference.resolvedType instanceof StructType cast &&
                    cast.fields.length == 0)) {
                addType(transform.stateAndInputsTypeReference, transform.locationRange, typeSorterAndSizer);
            }
        }
        buildFromCoreChannelLayout(typeSorterAndSizer);
        for (Connection connection : compilationElements.systemArchitecture.connections) {
            if (connection.source.resolvedPortGroup != null && connection.destination.resolvedPortGroup != null &&
                    connection.source.resolvedPortGroup.portA != null &&
                    connection.destination.resolvedPortGroup.portB != null &&
                    connection.source.resolvedPortGroup.portA.typeReference.resolvedType !=
                            connection.destination.resolvedPortGroup.portA.typeReference.resolvedType) {
                compilationErrorList.addError(
                        "Types of connecting port groups '" + connection.source.instanceName + "." +
                                connection.source.portGroupName + "' and '" + connection.destination.instanceName +
                                "." + connection.destination.portGroupName + "' must match", connection.locationRange);
            }
        }
        compilationElements.typeTopologicalOrder = typeSorterAndSizer.result.toArray(new String[0]);
    }

    private void createStateAndInputTypes(Transform transform, String transformName,
                                          TypeSorterAndSizer typeSorterAndSizer) {
        transform.stateTypeReference = new TypeReference(transform.locationRange, transformName + "State",
                new StructType(collectStateFields(transform).toArray(StructType.Field.EMPTY_ARRAY)), null);
        addType(transform.stateTypeReference, transform.locationRange, typeSorterAndSizer);
        transform.inputsTypeReference = new TypeReference(transform.locationRange, transformName + "Inputs",
                new StructType(collectInputFields(transform).toArray(StructType.Field.EMPTY_ARRAY)), null);
        addType(transform.inputsTypeReference, transform.locationRange, typeSorterAndSizer);
        transform.stateAndInputsTypeReference = new TypeReference(transform.locationRange,
                transformName + "StateAndInputs", new StructType(
                new StructType.Field[]{new StructType.Field("State", transform.stateTypeReference),
                        new StructType.Field("Inputs", transform.inputsTypeReference)}), null);
    }

    private void buildFromCoreChannelLayout(TypeSorterAndSizer typeSorterAndSizer) {
        LinkedList<StructType.Field> fromCoreMessagesWordFields = new LinkedList<>();
        for (Connection connection : compilationElements.systemArchitecture.hostMessageRouter.connectionsWithInstanceAsDestination) {
            if (connection.source.resolvedPortGroup != null && connection.source.resolvedPortGroup.portA != null) {
                fromCoreMessagesWordFields.add(new StructType.Field(connection.source.instanceName,
                        connection.source.resolvedPortGroup.portA.typeReference));
            }
        }
        TypeReference fromCoreMessagesTypeReference = new TypeReference(null, "FromCoreMessagesWord",
                new StructType(fromCoreMessagesWordFields.toArray(StructType.Field.EMPTY_ARRAY)), null);
        addType(fromCoreMessagesTypeReference, null, typeSorterAndSizer);
        ArrayList<StructType.Field> tracingAndFromCoreMessageWordFields = new ArrayList<>();
        TypeReference tracingTypeReference;
        if (compilationElements.includeTracing) {
            LinkedList<StructType.Field> tracingFields = new LinkedList<>();
            for (Map.Entry<String, Instance> entry : compilationElements.systemArchitecture.instances.entrySet()) {
                Instance instance = entry.getValue();
                if (instance != compilationElements.systemArchitecture.hostMessageRouter &&
                        instance.resolvedTransform != null) {
                    tracingFields.add(new StructType.Field(entry.getKey(),
                            instance.resolvedTransform.stateAndInputsTypeReference));
                }
            }
            tracingTypeReference = new TypeReference(null, "TraceWord",
                    new StructType(tracingFields.toArray(StructType.Field.EMPTY_ARRAY)), null);
            addType(tracingTypeReference, null, typeSorterAndSizer);
            tracingAndFromCoreMessageWordFields.add(new StructType.Field("Trace", tracingTypeReference));
        } else {
            tracingTypeReference = null;
        }
        tracingAndFromCoreMessageWordFields.add(
                new StructType.Field("FromCoreMessages", fromCoreMessagesTypeReference));
        TypeReference tracingAndFromCoreMessagesWord = new TypeReference(null, "TraceAndFromCoreMessagesWord",
                new StructType(tracingAndFromCoreMessageWordFields.toArray(StructType.Field.EMPTY_ARRAY)), null);
        addType(tracingAndFromCoreMessagesWord, null, typeSorterAndSizer);
        int fromCoreChannelWidth = SystemArchitecture.TO_HOST_MESSAGE_WORD_WIDTH - 1;
        SystemArchitecture.FromCoreChannelLayout layout;
        while (true) {
            int fromCoreTraceChannels = tracingTypeReference != null ?
                    getChannelCount(tracingTypeReference.resolvedType, fromCoreChannelWidth) : 0;
            int fromCoreTotalChannels = fromCoreTraceChannels;
            for (Connection connection : compilationElements.systemArchitecture.hostMessageRouter.connectionsWithInstanceAsDestination) {
                int end = fromCoreTotalChannels;
                if (connection.source.resolvedPortGroup.nonBlankTypeReference != null &&
                        connection.source.resolvedPortGroup.nonBlankTypeReference.resolvedType != null) {
                    end += getChannelCount(connection.source.resolvedPortGroup.nonBlankTypeReference.resolvedType,
                            fromCoreChannelWidth);
                }
                connection.fromCoreChannelRange = new Connection.ChannelRange(fromCoreTotalChannels, end);
                fromCoreTotalChannels = end;
            }
            layout = new SystemArchitecture.FromCoreChannelLayout(fromCoreChannelWidth, tracingTypeReference,
                    fromCoreTraceChannels, fromCoreTotalChannels);
            if (layout.totalChannels() + 2 <=
                    (1 << (SystemArchitecture.TO_HOST_MESSAGE_WORD_WIDTH - fromCoreChannelWidth))) {
                break;
            }
            fromCoreChannelWidth--;
            if (fromCoreChannelWidth == 0) {
                throw new RuntimeException("Internal error, cannot find tracing chunk bits");
            }
        }
        compilationElements.systemArchitecture.fromCoreChannelLayout = layout;
    }

    private void compileTransformRegion(StatementStep region, Transform transform) {
        boolean[] inRegion = new boolean[transform.idGenerator.getCounter()];
        RegionMarker regionMarker = new RegionMarker(compilationErrorList,
                new boolean[transform.idGenerator.getCounter()], inRegion, region.terminatingRegions);
        regionMarker.markRegionAndCollectTerminations(region.unconditionalSuccessor);
        if (regionMarker.foundCycle) {
            return;
        }
        for (StatementStep.TerminatingRegionAndVersion terminatingRegion : region.terminatingRegions) {
            new ReachabilityTreeBuilder(region, inRegion).build(terminatingRegion.terminatingRegion);
        }
        for (VariableOrPort variableOrPort : transform.variablesOrPorts) {
            for (Statement mergePoint : region.mergePoints) {
                BinaryDecisionTree mergePointTree = BinaryDecisionTree.NOT_REACHED;
                TerminalListBuilder mergePointTerminals = new TerminalListBuilder();
                int registerTerminal = mergePointTerminals.add(VersionTerminalBeginningOfCycle.INSTANCE);
                for (StatementNonbranching predecessor : mergePoint.unconditionalPredecessors) {
                    if (predecessor instanceof StatementStep) {
                        if (predecessor == region) {
                            mergePointTree = new BinaryDecisionTree(new BinaryDecisionTree.Node[0], registerTerminal);
                        }
                    } else if (inRegion[predecessor.id]) {
                        BinaryDecisionTree predecessorReachabilityTree = predecessor.regionAttributes.get(
                                region).reachabilityTree;
                        mergePointTree = BinaryDecisionTree.merge(mergePointTree,
                                BinaryDecisionTree.replaceReachedWithTerminal(predecessorReachabilityTree,
                                        mergePointTerminals.add(
                                                findLastAssignedValue(region, variableOrPort, predecessor))));
                    }
                }
                for (StatementIfWhile predecessor : mergePoint.thenPredecessors) {
                    if (inRegion[predecessor.id]) {
                        BinaryDecisionTree predecessorReachabilityTree = predecessor.regionAttributes.get(
                                region).reachabilityTree;
                        mergePointTree = BinaryDecisionTree.merge(mergePointTree,
                                BinaryDecisionTree.replaceReachedWithCondition(predecessorReachabilityTree, predecessor,
                                        mergePointTerminals.add(
                                                findLastAssignedValue(region, variableOrPort, predecessor)),
                                        BinaryDecisionTree.NOT_REACHED_TERMINAL));
                    }
                }
                for (StatementIfWhile predecessor : mergePoint.elsePredecessors) {
                    if (inRegion[predecessor.id]) {
                        BinaryDecisionTree predecessorReachabilityTree = predecessor.regionAttributes.get(
                                region).reachabilityTree;
                        mergePointTree = BinaryDecisionTree.merge(mergePointTree,
                                BinaryDecisionTree.replaceReachedWithCondition(predecessorReachabilityTree, predecessor,
                                        BinaryDecisionTree.NOT_REACHED_TERMINAL, mergePointTerminals.add(
                                                findLastAssignedValue(region, variableOrPort, predecessor))));
                    }
                }
                if (mergePointTree.root() != BinaryDecisionTree.NOT_REACHED_TERMINAL) {
                    mergePoint.regionAttributes.get(region).mergedValueByVariableOrPort.put(variableOrPort,
                            new BinaryDecisionTreeAndVariableTerminals(mergePointTree,
                                    mergePointTerminals.list.toArray(VersionTerminal.EMPTY_LIST)));
                }
            }
            for (StatementExpression assignment : variableOrPort.getAssignments()) {
                StatementRegionAttributes regionAttributes = assignment.regionAttributes.get(region);
                if (regionAttributes != null) {
                    collectVariableOrPortVersions(regionAttributes.versionAtEntryByVariableOrPort, assignment, region,
                            assignment.expression);
                }
            }
            for (StatementIfWhile statement : transform.ifWhiles) {
                StatementRegionAttributes regionAttributes = statement.regionAttributes.get(region);
                if (regionAttributes != null) {
                    collectVariableOrPortVersions(regionAttributes.versionAtEntryByVariableOrPort, statement, region,
                            statement.condition);
                }
            }
            BinaryDecisionTree nextStateTree = BinaryDecisionTree.NOT_REACHED;
            TerminalListBuilder nextStateTerminals = new TerminalListBuilder();
            for (StatementStep.TerminatingRegionAndVersion termination : region.terminatingRegions) {
                VersionTerminal version = getVersionAtStatementEntry(termination.terminatingRegion, region,
                        variableOrPort);
                termination.versionByVariableOrPort.put(variableOrPort, version);
                nextStateTree = BinaryDecisionTree.merge(nextStateTree, BinaryDecisionTree.replaceReachedWithTerminal(
                        termination.terminatingRegion.regionAttributes.get(region).reachabilityTree,
                        nextStateTerminals.add(version)));
            }
            region.nextStateByVariable.put(variableOrPort, new BinaryDecisionTreeAndVariableTerminals(nextStateTree,
                    nextStateTerminals.list.toArray(VersionTerminal.EMPTY_LIST)));
        }
    }

    private LinkedList<StructType.Field> collectStateFields(Transform transform) {
        LinkedList<StructType.Field> result = new LinkedList<>();
        for (VariableOrPort variable : transform.variablesOrPorts) {
            if (variable instanceof StatementVariableDeclaration cast) {
                result.add(new StructType.Field(cast.getName(), cast.typeReference));
            }
        }
        for (StatementStep region : transform.regions) {
            result.add(new StructType.Field(region.getAtVariableName(),
                    new TypeReference(null, "Bit", compilationElements.BIT_TYPE, null)));
        }
        return result;
    }

    private static LinkedList<StructType.Field> collectInputFields(Transform transform) {
        LinkedList<StructType.Field> result = new LinkedList<>();
        for (PortGroup portGroup : transform.portGroups) {
            if (portGroup.portA != null && portGroup.portA.direction == PortDirection.Input) {
                result.add(new StructType.Field(portGroup.portA.name, portGroup.portA.typeReference));
            }
            if (portGroup.portB != null && portGroup.portB.direction == PortDirection.Input) {
                result.add(new StructType.Field(portGroup.portB.name, portGroup.portB.typeReference));
            }
        }
        return result;
    }

    private void addImplicitVariablesForMacros(Transform transform) {
        for (PortGroup entry : transform.portGroups) {
            if (entry.largestWriteWhatByteCount != 0) {
                entry.writeAccumulatorValueVariable = new StatementVariableDeclaration(entry.locationRange,
                        transform.locationRange,
                        new TypeReference(entry.locationRange, "Bit", compilationElements.BIT_TYPE,
                                (entry.largestWriteWhatByteCount + entry.dataFieldByteCount) << 3), null,
                        entry.name + "WriteAccumulatorValue", transform.idGenerator.generateId());
                entry.writeAccumulatorByteCountVariable = new StatementVariableDeclaration(entry.locationRange,
                        transform.locationRange,
                        new TypeReference(entry.locationRange, "Bit", compilationElements.BIT_TYPE, 32 -
                                Integer.numberOfLeadingZeros(
                                        entry.largestWriteWhatByteCount + entry.dataFieldByteCount)), null,
                        entry.name + "WriteAccumulatorByteCount", transform.idGenerator.generateId());
                entry.writeAccumulatorLastVariable = new StatementVariableDeclaration(entry.locationRange,
                        transform.locationRange,
                        new TypeReference(entry.locationRange, "Bit", compilationElements.BIT_TYPE, null), null,
                        entry.name + "WriteAccumulatorLast", transform.idGenerator.generateId());
                transform.variablesOrPorts.add(entry.writeAccumulatorValueVariable);
                transform.variablesOrPorts.add(entry.writeAccumulatorByteCountVariable);
                transform.variablesOrPorts.add(entry.writeAccumulatorLastVariable);
            }
            if (entry.dataFieldByteCount != 0) {
                entry.readBusPosition = new StatementVariableDeclaration(entry.locationRange, transform.locationRange,
                        new TypeReference(entry.locationRange, "Bit", compilationElements.BIT_TYPE,
                                32 - Integer.numberOfLeadingZeros(entry.dataFieldByteCount)), null,
                        entry.name + "ReadBusPosition", transform.idGenerator.generateId());
                transform.variablesOrPorts.add(entry.readBusPosition);
            }
        }
    }

    private void sizeAndSortDeclaredTypes(TypeSorterAndSizer typeSorterAndSizer) {
        for (Map.Entry<String, Type> entry : compilationElements.types.entrySet()) {
            typeSorterAndSizer.add(null, entry.getKey(), entry.getValue());
        }
    }

    private void resolveTypeDefinitions() {
        for (Type type : compilationElements.types.values()) {
            if (type instanceof StructType cast) {
                for (StructType.Field field : cast.fields) {
                    resolveTypeReference(compilationElements, compilationErrorList, field.type());
                }
            } else if (type instanceof OneOfType cast) {
                for (TypeReference option : cast.options) {
                    resolveTypeReference(compilationElements, compilationErrorList, option);
                }
            }
        }
    }

    private void resolveTransform(Instance instance) {
        if (!isInferredTransform(instance)) {
            instance.resolvedTransform = compilationElements.transforms.get(instance.transformName);
            if (instance.resolvedTransform == null) {
                compilationErrorList.addError("Transform '" + instance.transformName + "' doesn't exist",
                        instance.locationRange);
            } else {
                instance.resolvedTransform.isInstantiated = true;
                instance.outputEndpoints.add("Error");
            }
        }
    }

    private static boolean isInferredTransform(Instance instance) {
        return instance != null &&
                (instance.transformName.equals(Transform.QUEUE) || instance.transformName.equals(Transform.RAM));
    }

    private void setInferredParameters(Connection.Endpoint endpoint, Connection.Endpoint oppositeEndpoint) {
        if (endpoint.resolvedInstance == null || oppositeEndpoint.resolvedInstance == null ||
                oppositeEndpoint.resolvedInstance.resolvedTransform == null) {
            return;
        }
        PortGroup portGroup = oppositeEndpoint.resolvedInstance.resolvedTransform.findPortGroup(
                oppositeEndpoint.portGroupName);
        if (portGroup == null || portGroup.typeReference == null) {
            return;
        }
        if (endpoint.resolvedInstance.transformName.equals(Transform.QUEUE)) {
            TypeReference nonBlankType = getNonBlankType(portGroup.typeReference.resolvedType,
                    compilationElements.BLANK_TYPE);
            if (nonBlankType == null) {
                compilationErrorList.addError(
                        "Queue port group type must be oneof type with two options: Blank and element type",
                        endpoint.locationRange);
                return;
            }
            if (endpoint.resolvedInstance.inferredQueuePortGroupType == null) {
                endpoint.resolvedInstance.inferredQueuePortGroupType = portGroup.typeReference;
            } else if (endpoint.resolvedInstance.inferredQueuePortGroupType.resolvedType !=
                    portGroup.typeReference.resolvedType) {
                compilationErrorList.addError("Inferred element type of Queue transform is inconsistent",
                        endpoint.locationRange);
            }
        } else if (endpoint.resolvedInstance.transformName.equals(Transform.RAM)) {
            if (endpoint.portGroupName.equals(PortGroup.RAM_READ_REQUEST)) {
                endpoint.resolvedInstance.inferredReadRequestType = portGroup.typeReference;
                StructType.Field onlyField = getOnlyStructField(portGroup.typeReference);
                if (onlyField == null) {
                    compilationErrorList.addError(
                            "RAM read request type must be a struct with just one field called Address",
                            endpoint.locationRange);
                    return;
                }
                inferAddressWidth(endpoint, onlyField);
            }
            if (endpoint.portGroupName.equals(PortGroup.RAM_READ_RESPONSE)) {
                endpoint.resolvedInstance.inferredReadResponseType = portGroup.typeReference;
                StructType.Field onlyField = getOnlyStructField(portGroup.typeReference);
                if (onlyField == null) {
                    compilationErrorList.addError(
                            "RAM read response type must be a struct with just one field called Value",
                            endpoint.locationRange);
                    return;
                }
                inferRAMElementType(endpoint, onlyField);
            }
            if (endpoint.portGroupName.equals(PortGroup.RAM_WRITE_REQUEST)) {
                endpoint.resolvedInstance.inferredWriteRequestType = portGroup.typeReference;
                TypeReference nonBlankType = getNonBlankType(portGroup.typeReference.resolvedType,
                        compilationElements.BLANK_TYPE);
                if (nonBlankType != null && nonBlankType.resolvedType instanceof StructType castOuter &&
                        castOuter.fields.length == 2) {
                    inferAddressWidth(endpoint, castOuter.fields[0]);
                    inferRAMElementType(endpoint, castOuter.fields[1]);
                } else {
                    compilationErrorList.addError(
                            "RAM write request type must be a struct with two fields: Address and Value",
                            endpoint.locationRange);
                }
            }
        } else {
            throw new RuntimeException("Unsupported case");
        }
    }

    private StructType.Field getOnlyStructField(TypeReference typeReference) {
        TypeReference nonBlankType = getNonBlankType(typeReference.resolvedType, compilationElements.BLANK_TYPE);
        if (nonBlankType != null && nonBlankType.resolvedType instanceof StructType castOuter &&
                castOuter.fields.length == 1) {
            return castOuter.fields[0];
        }
        return null;
    }

    private void inferAddressWidth(Connection.Endpoint endpoint, StructType.Field addressField) {
        if (addressField.name().equals("Address") && addressField.type().resolvedType instanceof StructType castInner &&
                castInner.fields.length == 1) {
            StructType.Field innerField = castInner.fields[0];
            if (!(innerField.name().equals("Address") && innerField.type().resolvedType instanceof BitType &&
                    innerField.type().arraySize != null)) {
                compilationErrorList.addError("Address field must be of type Bit[N]", endpoint.locationRange);
                return;
            }
            if (endpoint.resolvedInstance.inferredAddressWidth == null ||
                    endpoint.resolvedInstance.inferredAddressWidth.intValue() ==
                            innerField.type().arraySize.intValue()) {
                endpoint.resolvedInstance.inferredAddressWidth = innerField.type().arraySize;
            } else {
                compilationErrorList.addError("Address width is inconsistent", endpoint.resolvedInstance.locationRange);
            }
        } else {
            compilationErrorList.addError("Address type must be a struct with just one field called Address",
                    endpoint.resolvedInstance.locationRange);
        }
    }

    private void inferRAMElementType(Connection.Endpoint endpoint, StructType.Field field) {
        if (!field.name().equals("Value")) {
            compilationErrorList.addError(
                    "Read response or write request type must be struct with a field called Value",
                    endpoint.locationRange);
            return;
        }
        if (endpoint.resolvedInstance.inferredRAMValueType == null) {
            endpoint.resolvedInstance.inferredRAMValueType = field.type();
        } else if (endpoint.resolvedInstance.inferredRAMValueType.resolvedType != field.type().resolvedType) {
            compilationErrorList.addError("Inferred element type of RandomAccessMemory transform is inconsistent",
                    endpoint.locationRange);
        }
    }

    private void resolveEndpoints() {
        int toCoreDestinationCounter = 1;
        for (Connection connection : compilationElements.systemArchitecture.connections) {
            resolveInstance(connection.source);
            resolveInstance(connection.destination);
            boolean sourceIsInferred = isInferredTransform(connection.source.resolvedInstance);
            boolean destinationIsInferred = isInferredTransform(connection.destination.resolvedInstance);
            if (sourceIsInferred && destinationIsInferred) {
                compilationErrorList.addError("At least one side of connection must be user transform",
                        connection.locationRange);
            }
            if (sourceIsInferred) {
                setInferredParameters(connection.source, connection.destination);
            }
            if (destinationIsInferred) {
                setInferredParameters(connection.destination, connection.source);
            }
        }
        for (Instance instance : compilationElements.systemArchitecture.instances.values()) {
            if (instance.transformName.equals(Transform.QUEUE)) {
                if (instance.inferredQueuePortGroupType != null) {
                    LinkedList<PortGroup> portGroups = new LinkedList<>();
                    portGroups.add(new PortGroup(null, "Producer", instance.inferredQueuePortGroupType));
                    portGroups.add(new PortGroup(null, "Consumer", instance.inferredQueuePortGroupType));
                    instance.resolvedTransform = new Transform(null, portGroups, null, compilationElements.BIT_TYPE,
                            new IdGenerator());
                    instance.resolvedTransform.stateAndInputsTypeReference = new TypeReference(null, "Blank",
                            compilationElements.BLANK_TYPE, null);
                } else {
                    compilationErrorList.addError("Cannot resolve Queue element type", instance.locationRange);
                }
            } else if (instance.transformName.equals(Transform.RAM)) {
                if (instance.inferredRAMValueType != null && instance.inferredAddressWidth != null) {
                    LinkedList<PortGroup> portGroups = new LinkedList<>();
                    portGroups.add(new PortGroup(null, "ReadRequest", instance.inferredReadRequestType));
                    portGroups.add(new PortGroup(null, "ReadResponse", instance.inferredReadResponseType));
                    portGroups.add(new PortGroup(null, "WriteRequest", instance.inferredWriteRequestType));
                    instance.resolvedTransform = new Transform(null, portGroups, null, null, new IdGenerator());
                    instance.resolvedTransform.stateAndInputsTypeReference = new TypeReference(null, "Blank",
                            compilationElements.BLANK_TYPE, null);
                } else {
                    compilationErrorList.addError("Cannot resolve RandomAccessMemory element and address width type",
                            instance.locationRange);
                }
            }
        }
        for (Connection connection : compilationElements.systemArchitecture.connections) {
            if (connection.source.resolvedInstance != null &&
                    !connection.source.resolvedInstance.outputEndpoints.add(connection.source.portGroupName) &&
                    connection.kind == Connection.Kind.WireWithBackpressure) {
                compilationErrorList.addError("Port group '" + connection.source.portGroupName +
                        "' is connected to more than one destination", connection.source.locationRange);
            }
            if (connection.destination.resolvedInstance != null &&
                    !connection.destination.resolvedInstance.inputEndpoints.add(connection.destination.portGroupName)) {
                compilationErrorList.addError("Port group '" + connection.destination.portGroupName +
                        "' is connected to more than one source", connection.destination.locationRange);
            }
            if (connection.source.resolvedInstance == null || connection.destination.resolvedInstance == null ||
                    connection.source.resolvedInstance.resolvedTransform == null ||
                    connection.destination.resolvedInstance.resolvedTransform == null) {
                continue;
            }
            connection.source.resolvedInstance.connectionsWithInstanceAsSource.add(connection);
            connection.destination.resolvedInstance.connectionsWithInstanceAsDestination.add(connection);
            resolveEndpoint(connection.source);
            resolveEndpoint(connection.destination);
            if (connection.source.resolvedInstance == compilationElements.systemArchitecture.hostMessageRouter) {
                if (connection.kind != Connection.Kind.Wire ||
                        !connection.source.portGroupName.equals("To" + connection.destination.instanceName)) {
                    compilationErrorList.addError(
                            "HostMessageRouter source port group name should be 'To' + destination instance name connected through plain wire (without backpressure)",
                            connection.source.locationRange);
                    continue;
                }
                if (connection.destination.resolvedPortGroup == null) {
                    continue;
                }
                connection.source.resolvedPortGroup = new PortGroup(null, connection.source.portGroupName,
                        connection.destination.resolvedPortGroup.typeReference);
                compilationElements.systemArchitecture.hostMessageRouter.resolvedTransform.portGroups.add(
                        connection.source.resolvedPortGroup);
                connection.destination.resolvedInstance.toCoreDestinationIndex = toCoreDestinationCounter++;
            }
            if (connection.destination.resolvedInstance == compilationElements.systemArchitecture.hostMessageRouter) {
                if (!connection.destination.portGroupName.equals("From" + connection.source.instanceName)) {
                    compilationErrorList.addError(
                            "HostMessageRouter destination port group name should be 'From' + source instance name",
                            connection.destination.locationRange);
                    continue;
                }
                if (connection.kind == Connection.Kind.WireWithBackpressure) {
                    compilationErrorList.addError("Connections to HostMessageRouter must be of kind wire",
                            connection.destination.locationRange);
                    continue;
                }
                if (connection.source.resolvedPortGroup == null) {
                    continue;
                }
                connection.destination.resolvedPortGroup = new PortGroup(null, connection.destination.portGroupName,
                        connection.source.resolvedPortGroup.typeReference);
                compilationElements.systemArchitecture.hostMessageRouter.resolvedTransform.portGroups.add(
                        connection.destination.resolvedPortGroup);
            }
            if ((connection.destination.resolvedInstance.resolvedTransform ==
                    compilationElements.systemArchitecture.hbmChannelTransform ||
                    connection.source.resolvedInstance.resolvedTransform ==
                            compilationElements.systemArchitecture.hbmChannelTransform) &&
                    connection.kind != Connection.Kind.WireWithBackpressure) {
                compilationErrorList.addError("Connections to HBMChannel must be of kind wire with backpressure",
                        connection.destination.locationRange);
                continue;
            }
            if (connection.source.resolvedPortGroup != null && connection.destination.resolvedPortGroup != null) {
                createPorts(connection.source, connection.kind, PortDirection.Output);
                createPorts(connection.destination, connection.kind, PortDirection.Input);
                if (connection.destination.resolvedInstance ==
                        compilationElements.systemArchitecture.hostMessageRouter &&
                        connection.source.resolvedPortGroup.nonBlankTypeReference == null) {
                    compilationErrorList.addError(
                            "Connection type to HostMessageRouter must be of oneof with two values: Blank and message type",
                            connection.destination.locationRange);
                }
            }
        }
        compilationElements.systemArchitecture.toCoreDestinationBits =
                toCoreDestinationCounter != 0 ? 32 - Integer.numberOfLeadingZeros(toCoreDestinationCounter - 1) : 0;
        for (Map.Entry<String, Instance> instanceEntry : compilationElements.systemArchitecture.instances.entrySet()) {
            Instance instance = instanceEntry.getValue();
            if (instance.resolvedTransform != null && instance.resolvedTransform.body != null) {
                for (PortGroup portGroup : instance.resolvedTransform.portGroups) {
                    if (portGroup.connectionKind == null ||
                            !(portGroup.portA.direction == PortDirection.Input ? instance.inputEndpoints :
                                    instance.outputEndpoints).contains(portGroup.name)) {
                        compilationErrorList.addError(
                                "Port group '" + portGroup.name + "' of instance '" + instanceEntry.getKey() +
                                        "' is not connected", instance.locationRange);
                    }
                }
            }
        }
    }

    private void addImplicitTransforms() {
        compilationElements.systemArchitecture.hostMessageRouter = new Instance(null, "HostMessageRouterTransform",
                Map.of());
        compilationElements.systemArchitecture.instances.put("HostMessageRouter",
                compilationElements.systemArchitecture.hostMessageRouter);
        Transform hostMessageRouterTransform = new Transform(null, new LinkedList<>(), null,
                compilationElements.BIT_TYPE, new IdGenerator());
        hostMessageRouterTransform.stateAndInputsTypeReference = new TypeReference(null, "Blank",
                compilationElements.BLANK_TYPE, null);
        compilationElements.transforms.put("HostMessageRouterTransform", hostMessageRouterTransform);
        for (Connection connection : compilationElements.systemArchitecture.connections) {
            compilationElements.systemArchitecture.includeEthernet |= (
                    connection.source.instanceName.equals(Instance.ETHERNET) ||
                            connection.destination.instanceName.equals(Instance.ETHERNET));
            compilationElements.systemArchitecture.includeHBM |= (connection.source.instanceName.startsWith("HBM") ||
                    connection.destination.instanceName.startsWith("HBM"));
        }
        if (compilationElements.systemArchitecture.includeHBM) {
            compilationElements.systemArchitecture.hbmChannelTransform = new Transform(null, Arrays.asList(
                    new PortGroup(null, "ReadRequest", new TypeReference(null, "BlankOrHBM28x32ReadRequest",
                            compilationElements.types.get("BlankOrHBM28x32ReadRequest"), null)),
                    new PortGroup(null, "ReadResponse", new TypeReference(null, "BlankOrHBM28x32ReadResponse",
                            compilationElements.types.get("BlankOrHBM28x32ReadResponse"), null)),
                    new PortGroup(null, "WriteRequestAddress",
                            new TypeReference(null, "BlankOrHBM28x32WriteRequestAddress",
                                    compilationElements.types.get("BlankOrHBM28x32WriteRequestAddress"), null)),
                    new PortGroup(null, "WriteRequestData", new TypeReference(null, "BlankOrHBM28x32WriteRequestData",
                            compilationElements.types.get("BlankOrHBM28x32WriteRequestData"), null)),
                    new PortGroup(null, "WriteResponse", new TypeReference(null, "BlankOrHBM28x32WriteResponse",
                            compilationElements.types.get("BlankOrHBM28x32WriteResponse"), null))), null, null,
                    new IdGenerator());
            compilationElements.systemArchitecture.hbmChannelTransform.stateAndInputsTypeReference = new TypeReference(
                    null, "Blank", compilationElements.BLANK_TYPE, null);
            compilationElements.transforms.put(Transform.HBM_CHANNEL,
                    compilationElements.systemArchitecture.hbmChannelTransform);
            for (int channel = 0; channel < SystemArchitecture.HBM_CHANNELS; channel++) {
                compilationElements.systemArchitecture.instances.put(SystemArchitecture.getHBMChannelInstanceName(channel),
                        new Instance(null, "HBMChannel", null));
            }
        }
        if (compilationElements.systemArchitecture.includeEthernet) {
            compilationElements.systemArchitecture.instances.put(Instance.ETHERNET,
                    new Instance(null, "EthernetTransform", Map.of()));
            LinkedList<PortGroup> ethernetPortGroups = new LinkedList<>();
            TypeReference network32WordTypeReference = new TypeReference(null, "Network32Word",
                    compilationElements.types.get("Network32Word"), null);
            ethernetPortGroups.add(new PortGroup(null, "Send", network32WordTypeReference));
            ethernetPortGroups.add(new PortGroup(null, "Receive", network32WordTypeReference));
            Transform ethernetTransform = new Transform(null, ethernetPortGroups, null, compilationElements.BIT_TYPE,
                    new IdGenerator());
            ethernetTransform.stateAndInputsTypeReference = new TypeReference(null, "EthernetStateAndInputs",
                    new StructType(new StructType.Field[]{new StructType.Field("Send", network32WordTypeReference),}),
                    null);
            compilationElements.transforms.put("EthernetTransform", ethernetTransform);
        }
        compilationElements.systemArchitecture.instances.put("CMSBridge",
                new Instance(null, "CMSBridgeTransform", Map.of()));
        LinkedList<PortGroup> cmsBridgePorts = new LinkedList<>();
        TypeReference cmsReadRequestTypeReference = new TypeReference(null, "BlankOrCMSReadRequest",
                compilationElements.types.get("BlankOrCMSReadRequest"), null);
        cmsBridgePorts.add(new PortGroup(null, "Request", cmsReadRequestTypeReference));
        cmsBridgePorts.add(new PortGroup(null, "Response", new TypeReference(null, "BlankOrCMSReadResponse",
                compilationElements.types.get("BlankOrCMSReadResponse"), null)));
        Transform cmsTransform = new Transform(null, cmsBridgePorts, null, compilationElements.BIT_TYPE,
                new IdGenerator());
        cmsTransform.stateAndInputsTypeReference = new TypeReference(null, "CMSBridgeStateAndInputs",
                new StructType(new StructType.Field[]{new StructType.Field("Request", cmsReadRequestTypeReference),}),
                null);
        compilationElements.transforms.put("CMSBridgeTransform", cmsTransform);
        compilationElements.systemArchitecture.connections.add(new Connection(null, Connection.Kind.Wire,
                new Connection.Endpoint(null, "HostMessageRouter", "ToCMSBridge"),
                new Connection.Endpoint(null, "CMSBridge", "Request")));
        compilationElements.systemArchitecture.connections.add(
                new Connection(null, Connection.Kind.Wire, new Connection.Endpoint(null, "CMSBridge", "Response"),
                        new Connection.Endpoint(null, "HostMessageRouter", "FromCMSBridge")));
    }

    private void collectVariableOrPortVersions(TreeMap<VariableOrPort, VersionTerminal> versionAtEntryByVariableOrPort,
                                               Statement location, StatementStep region, Expression expression) {
        switch (expression) {
            case ExpressionName castName -> {
                if (castName.resolvedEntity instanceof VariableOrPort castVariableOrPort) {
                    versionAtEntryByVariableOrPort.put(castVariableOrPort,
                            getVersionAtStatementEntry(location, region, castVariableOrPort));
                }
            }
            case ExpressionConstant expressionConstant -> {
            }
            case ExpressionBinaryOperator castBinaryOperator -> {
                collectVariableOrPortVersions(versionAtEntryByVariableOrPort, location, region, castBinaryOperator.a);
                collectVariableOrPortVersions(versionAtEntryByVariableOrPort, location, region, castBinaryOperator.b);
            }
            case ExpressionPart castPart -> {
                collectVariableOrPortVersions(versionAtEntryByVariableOrPort, location, region, castPart.sub);
            }
            case ExpressionObject castObject -> {
                for (FieldOrParameter fieldOrParameter : castObject.fields.values()) {
                    collectVariableOrPortVersions(versionAtEntryByVariableOrPort, location, region,
                            fieldOrParameter.expression());
                }
            }
            case ExpressionFunction castFunction -> {
                for (Expression parameter : castFunction.positionalParameters) {
                    collectVariableOrPortVersions(versionAtEntryByVariableOrPort, location, region, parameter);
                }
                for (FieldOrParameter fieldOrParameter : castFunction.namedParameters.values()) {
                    collectVariableOrPortVersions(versionAtEntryByVariableOrPort, location, region,
                            fieldOrParameter.expression());
                }
            }
            case ExpressionUnaryOperator castUnaryOperator -> {
                collectVariableOrPortVersions(versionAtEntryByVariableOrPort, location, region, castUnaryOperator.sub);
            }
            case ExpressionIs castIs -> {
                collectVariableOrPortVersions(versionAtEntryByVariableOrPort, location, region, castIs.sub);
            }
            case null, default -> throw new RuntimeException("Unhandled case");
        }
    }

    static TypeReference getNonBlankType(Type type, StructType blankType) {
        return type instanceof OneOfType castOneOf && castOneOf.options.length == 2 &&
                castOneOf.options[0].resolvedType == blankType ? castOneOf.options[1] : null;
    }

    private static int getChannelCount(Type type, int tracingChannelWidth) {
        return (type.totalBits + tracingChannelWidth - 1) / tracingChannelWidth;
    }

    private void addType(TypeReference typeReference, SourceFilenameAndLocationRange locationRange,
                         TypeSorterAndSizer sorter) {
        if (compilationElements.types.put(typeReference.name, typeReference.resolvedType) != null) {
            compilationErrorList.addError("Name '" + typeReference.name + "' is reserved", locationRange);
        }
        sorter.add(typeReference.locationRange, typeReference.name, typeReference.resolvedType);
    }

    private void createPorts(Connection.Endpoint endpoint, Connection.Kind connectionKind, PortDirection direction) {
        PortGroup resolvedPortGroup = endpoint.resolvedPortGroup;
        if (resolvedPortGroup == null) {
            return;
        }
        TypeReference typeReference = resolvedPortGroup.typeReference;
        if (typeReference == null) {
            return;
        }
        resolvedPortGroup.nonBlankTypeReference = getNonBlankType(typeReference.resolvedType,
                compilationElements.BLANK_TYPE);
        if (resolvedPortGroup.connectionKind != null) {
            if (resolvedPortGroup.connectionKind != connectionKind || resolvedPortGroup.portA.direction != direction) {
                compilationErrorList.addError(
                        "Connection kind and direction for port group '" + endpoint.portGroupName +
                                "' must agree when port group appears in more than one connection",
                        endpoint.locationRange);
            }
            return;
        }
        resolvedPortGroup.connectionKind = connectionKind;
        Transform resolvedTransform = endpoint.resolvedInstance.resolvedTransform;
        switch (connectionKind) {
            case Wire -> resolvedPortGroup.portA = new Port(resolvedPortGroup.locationRange, resolvedPortGroup.name,
                    typeReference, direction, resolvedTransform.idGenerator.generateId());
            case WireWithBackpressure -> {
                resolvedPortGroup.portA = new Port(resolvedPortGroup.locationRange, resolvedPortGroup.name + "Word",
                        typeReference, direction, resolvedTransform.idGenerator.generateId());
                resolvedPortGroup.portB = new Port(resolvedPortGroup.locationRange, resolvedPortGroup.name + "Ready",
                        new TypeReference(null, "Bit", compilationElements.BIT_TYPE, null),
                        direction == PortDirection.Output ? PortDirection.Input : PortDirection.Output,
                        resolvedTransform.idGenerator.generateId());
            }
            default -> throw new RuntimeException("Unhandled case");
        }
    }

    static VersionTerminal getVersionAtStatementEntry(Statement location, StatementStep region,
                                                      VariableOrPort variableOrPort) {
        if (variableOrPort instanceof Port castPort && castPort.direction == PortDirection.Input) {
            return VersionTerminalInputPort.INSTANCE;
        }
        return location.regionAttributes.get(region).mergedValueByVariableOrPort != null ?
                new VersionTerminalMerged(region, location) :
                findLastAssignedValue(region, variableOrPort, getOnlyPredecessor(region, location));
    }

    static VersionTerminal findLastAssignedValue(StatementStep region, VariableOrPort variableOrPort, Statement node) {
        while (true) {
            if (node instanceof StatementExpression cast && cast.resolvedAssignmentTarget == variableOrPort) {
                return new VersionTerminalAssigned(region, cast);
            }
            if (node instanceof StatementStep) {
                return VersionTerminalBeginningOfCycle.INSTANCE;
            }
            if (node.regionAttributes.get(region).mergedValueByVariableOrPort != null) {
                return new VersionTerminalMerged(region, node);
            }
            node = getOnlyPredecessor(region, node);
        }
    }

    static Statement getOnlyPredecessor(StatementStep region, Statement node) {
        return node.regionAttributes.get(region).onlyPredecessor;
    }
}
