package dsl.flows.sde.models;

import dsl.flows.sde.models.statements.StatementVariableDeclaration;
import dsl.flows.sde.models.types.TypeReference;
import dsl.flows.sde.parser.SourceFilenameAndLocationRange;

public class PortGroup {
    public static final String RAM_READ_REQUEST = "ReadRequest";
    public static final String RAM_READ_RESPONSE = "ReadResponse";
    public static final String RAM_WRITE_REQUEST = "WriteRequest";

    public final SourceFilenameAndLocationRange locationRange;
    public final String name;
    public final TypeReference typeReference;
    public Connection.Kind connectionKind;
    public Port portA, portB;
    public int largestWriteWhatByteCount, dataFieldByteCount;
    public StatementVariableDeclaration writeAccumulatorValueVariable;
    public StatementVariableDeclaration writeAccumulatorByteCountVariable;
    public StatementVariableDeclaration writeAccumulatorLastVariable;
    public StatementVariableDeclaration readBusPosition;
    public TypeReference nonBlankTypeReference;

    public PortGroup(SourceFilenameAndLocationRange locationRange, String name, TypeReference typeReference) {
        this.locationRange = locationRange;
        this.name = name;
        this.typeReference = typeReference;
    }
}
