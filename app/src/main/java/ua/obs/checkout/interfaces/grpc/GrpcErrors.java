package ua.obs.checkout.interfaces.grpc;

import com.google.protobuf.Any;
import com.google.rpc.ErrorInfo;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import ua.obs.checkout.domain.CheckoutProblem;

/** Status plus an ErrorInfo reason under domain obs.checkout.v1. */
public final class GrpcErrors {
    private static final Logger LOG = LoggerFactory.getLogger(GrpcErrors.class);

    private GrpcErrors() { }

    public static StatusRuntimeException failure(Status status, String reason, String message) {
        var details = ErrorInfo.newBuilder().setDomain("obs.checkout.v1").setReason(reason).build();
        return StatusProto.toStatusRuntimeException(com.google.rpc.Status.newBuilder()
                .setCode(status.getCode().value()).setMessage(message).addDetails(Any.pack(details)).build());
    }

    public static StatusRuntimeException translate(RuntimeException error) {
        return switch (error) {
            case StatusRuntimeException grpc -> grpc;
            case CheckoutProblem problem -> switch (problem.kind()) {
                case INVALID -> failure(Status.INVALID_ARGUMENT, problem.code(), "Invalid request");
                case UNPROCESSABLE -> failure(Status.FAILED_PRECONDITION, problem.code(), "Precondition failed");
                case UNAUTHENTICATED -> failure(Status.UNAUTHENTICATED, problem.code(), "Authentication required");
                case FORBIDDEN -> failure(Status.PERMISSION_DENIED, problem.code(), "Access denied");
                case NOT_FOUND -> failure(Status.NOT_FOUND, problem.code(), "Not available");
                case CONFLICT -> failure(Status.FAILED_PRECONDITION, problem.code(), "Conflicting state");
                case LIMITED -> failure(Status.RESOURCE_EXHAUSTED, problem.code(), "Too many requests");
                case UNAVAILABLE -> failure(Status.UNAVAILABLE, problem.code(), "Dependency unavailable");
            };
            case DataAccessException store -> failure(Status.UNAVAILABLE, "STORE_UNAVAILABLE", "Checkout store unavailable");
            case CannotCreateTransactionException store -> failure(Status.UNAVAILABLE, "STORE_UNAVAILABLE", "Checkout store unavailable");
            default -> {
                LOG.error("Checkout operation failed: {}", error.getClass().getName());
                yield failure(Status.INTERNAL, "CHECKOUT_OPERATION_FAILED", "Operation failed");
            }
        };
    }
}
