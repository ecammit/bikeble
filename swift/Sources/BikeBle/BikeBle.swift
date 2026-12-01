// Swift conveniences over the Kotlin core: Kotlin `Flow`s become `AsyncStream`s.
@_exported import BikeBleCore
import Foundation

/// A Kotlin exception surfaced as a Swift `Error`.
public struct BikeBleError: Error, LocalizedError, CustomStringConvertible {
    public let throwable: KotlinThrowable
    public var message: String { throwable.message ?? String(describing: type(of: throwable)) }
    public var errorDescription: String? { message }
    public var description: String { message }
}

public enum BikeBleFlow {
    /// Streams the values of a Kotlin `Flow`. Cancelling the consuming task stops the collection.
    public static func stream<T>(_ flow: any Kotlinx_coroutines_coreFlow, of type: T.Type = T.self) -> AsyncStream<T> {
        AsyncStream { continuation in
            let handle = ObserveKt.observe(
                flow,
                onEach: { value in
                    if let typed = value as? T { continuation.yield(typed) }
                },
                onComplete: { _ in continuation.finish() }
            )
            continuation.onTermination = { _ in handle.cancel() }
        }
    }

    /// Like `stream`, but rethrows the exception that ended the flow.
    public static func throwingStream<T>(_ flow: any Kotlinx_coroutines_coreFlow, of type: T.Type = T.self) -> AsyncThrowingStream<T, Error> {
        AsyncThrowingStream { continuation in
            let handle = ObserveKt.observe(
                flow,
                onEach: { value in
                    if let typed = value as? T { continuation.yield(typed) }
                },
                onComplete: { failure in
                    if let failure { continuation.finish(throwing: BikeBleError(throwable: failure)) } else { continuation.finish() }
                }
            )
            continuation.onTermination = { _ in handle.cancel() }
        }
    }
}

public extension BikeComputer {
    /// Connection phase, battery, device info; emits the current value first.
    var stateUpdates: AsyncStream<DeviceState> { BikeBleFlow.stream(state, of: DeviceState.self) }

    /// Diagnostics: raw frames (when enabled) and warnings.
    var eventUpdates: AsyncStream<any BikeEvent> { BikeBleFlow.stream(events, of: (any BikeEvent).self) }

    /// Runs a sync, yielding progress; throws if the transfer is aborted.
    func syncUpdates() -> AsyncThrowingStream<any SyncProgress, Error> {
        BikeBleFlow.throwingStream(sync(), of: (any SyncProgress).self)
    }
}
