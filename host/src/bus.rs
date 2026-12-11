//! What the Host's D-Bus watchers need beyond zbus's async API, which each watcher runs on its own
//! thread inside `zbus::block_on`.

use std::future::poll_fn;
use std::io;
use std::pin::Pin;

use futures_core::Stream;
use zbus::message::Type;
use zbus::{Connection, Message, MessageStream};

/// The next message `stream` brings, or None once the connection has closed.
pub async fn next(stream: &mut MessageStream) -> Option<zbus::Result<Message>> {
    poll_fn(|cx| Pin::new(&mut *stream).poll_next(cx)).await
}

/// Calls `method` on `destination`'s object at `path` and hands back its reply as it came, an
/// error reply too, or fails when none comes within the connection's method timeout. zbus's own
/// `call_method` turns an error reply with one of the bus's standard names into an `fdo::Error`,
/// which drops the reply, and with it where the reply came among the signals and its serial.
pub async fn call<B>(
    bus: &Connection,
    destination: &str,
    path: &str,
    interface: &str,
    method: &str,
    body: &B,
) -> zbus::Result<Message>
where
    B: serde::Serialize + zbus::DynamicType,
{
    let call = Message::method_call(path, method)
        .destination(destination)
        .interface(interface)
        .build(body)?;
    let serial = call.primary_header().serial_num();
    // Listening before the call goes out, so its reply cannot slip past.
    let mut replies = MessageStream::from(bus);
    bus.send(&call).await?;
    let reply = async {
        while let Some(message) = next(&mut replies).await {
            let message = message?;
            if matches!(message.message_type(), Type::MethodReturn | Type::Error)
                && message.header().reply_serial() == Some(serial)
            {
                return Ok(message);
            }
        }
        Err(zbus::Error::InputOutput(
            io::Error::new(io::ErrorKind::BrokenPipe, "the bus closed").into(),
        ))
    };
    match bus.method_timeout() {
        Some(answer) => zruntime::SharedRuntime::current()?
            .timeout(answer, reply)
            .await
            .map_err(|e| zbus::Error::InputOutput(io::Error::from(e).into()))?,
        None => reply.await,
    }
}
