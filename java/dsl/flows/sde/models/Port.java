package dsl.flows.sde.models;

import dsl.flows.sde.models.statements.Statement;
import dsl.flows.sde.models.statements.StatementExpression;
import dsl.flows.sde.models.statements.VariableOrPort;
import dsl.flows.sde.models.types.BitType;
import dsl.flows.sde.models.types.TypeReference;
import dsl.flows.sde.parser.SourceFilenameAndLocationRange;

import java.util.TreeSet;

public class Port implements VariableOrPort {
    public final SourceFilenameAndLocationRange locationRange;
    public final String name;
    public final TypeReference typeReference;
    public final PortDirection direction;
    public final int id;
    public TreeSet<StatementExpression> assignments = new TreeSet<>(Statement.COMPARATOR);

    public Port(SourceFilenameAndLocationRange locationRange, String name, TypeReference typeReference,
                PortDirection direction, int id) {
        this.locationRange = locationRange;
        this.name = name;
        this.typeReference = typeReference;
        this.direction = direction;
        this.id = id;
    }

    @Override
    public int getId() {
        return id;
    }

    @Override
    public String getName() {
        return 'S' + name;
    }

    @Override
    public TypeReference getTypeReference(BitType bitType) {
        return typeReference;
    }

    @Override
    public TreeSet<StatementExpression> getAssignments() {
        return assignments;
    }

    @Override
    public SourceFilenameAndLocationRange getLocationRange() {
        return locationRange;
    }

    @Override
    public int compareTo(VariableOrPort other) {
        return getId() - other.getId();
    }
}
