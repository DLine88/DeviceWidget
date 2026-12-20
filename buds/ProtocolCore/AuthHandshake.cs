using System.Security.Cryptography;
using BudsTray.Core.Protocol;

namespace BudsTray.Core.Auth;

public sealed class AuthException : IOException
{
    public AuthException(string message, byte[]? finalReply = null) : base(message) => FinalReply = finalReply;

    /// <summary>A reply that should still be sent to the buds before closing (e.g. acking their rejection).</summary>
    public byte[]? FinalReply { get; }
}

/// <summary>
/// Mutual challenge-response over opcodes 0x50/0x51, as the buds expect it:
/// we challenge them, check their answer, ack; then they challenge us and send their verdict.
/// Pure state machine: it never touches a socket.
/// </summary>
public sealed class AuthHandshake(Func<int, byte[]> randomBytes)
{
    private const byte Challenge = 0x50;
    private const byte Result = 0x51;
    private const byte Version = 0x01;

    private enum State { Idle, WaitingAnswer, WaitingChallenge, WaitingResult, Done, Failed }

    private State _state = State.Idle;
    private byte _sequence;
    private byte[]? _expectedAnswer;
    private byte _answerSequence;
    private byte _ackSequence;

    public bool Done => _state == State.Done;

    public byte[] Start()
    {
        if (_state != State.Idle) throw new InvalidOperationException("Handshake already started");
        var challenge = randomBytes(16);
        _expectedAnswer = SaferPlus.ChallengeResponse(challenge);
        _state = State.WaitingAnswer;
        _answerSequence = _sequence++;
        return Request(Challenge, _answerSequence, [Version, .. challenge]);
    }

    public IReadOnlyList<byte[]> Feed(Frame frame)
    {
        if (frame.Opcode is not (Challenge or Result)) return [];
        if (_state is State.Idle or State.Done or State.Failed) return [];

        if (!frame.FromBuds)
            return OnReply(frame);
        return OnPeerRequest(frame);
    }

    private IReadOnlyList<byte[]> OnReply(Frame frame)
    {
        if (frame.Payload.Length < 2) Fail("Truncated handshake reply");
        var status = frame.Payload[0];
        var sequence = frame.Payload[1];
        var data = frame.Payload.AsSpan(2);

        if (frame.Opcode == Challenge)
        {
            if (_state != State.WaitingAnswer || sequence != _answerSequence) Fail("Unexpected challenge answer");
            if (status != 0) Fail($"Buds refused our challenge (status 0x{status:X2})");
            if (data.Length != 17 || data[0] != Version) Fail("Invalid challenge answer");
            if (!CryptographicOperations.FixedTimeEquals(data[1..], _expectedAnswer)) Fail("Buds gave the wrong challenge answer");
            _expectedAnswer = null;
            _state = State.WaitingChallenge;
            _ackSequence = _sequence++;
            return [Request(Result, _ackSequence, [Version, 0x00])];
        }

        // Ack of our result message: carries no authority, only check it is well formed.
        if (sequence != _ackSequence) return [];
        if (status != 0 || data.Length != 1 || data[0] != Version) Fail("Invalid result ack");
        return [];
    }

    private IReadOnlyList<byte[]> OnPeerRequest(Frame frame)
    {
        if (frame.Payload.Length < 1) Fail("Truncated handshake request");
        var sequence = frame.Payload[0];
        var data = frame.Payload.AsSpan(1);

        if (frame.Opcode == Challenge)
        {
            if (_state != State.WaitingChallenge) Fail("Buds challenged us out of order");
            if (data.Length != 17 || data[0] != Version) Fail("Invalid challenge from buds");
            _state = State.WaitingResult;
            return [Reply(Challenge, sequence, [Version, .. SaferPlus.ChallengeResponse(data[1..])])];
        }

        if (_state != State.WaitingResult || data.Length != 2 || data[0] != Version) Fail("Invalid verdict from buds");
        var reply = Reply(Result, sequence, [Version]);
        if (data[1] != 0)
        {
            _state = State.Failed;
            throw new AuthException("Buds rejected our answer", reply);
        }
        _state = State.Done;
        return [reply];
    }

    private static byte[] Request(byte opcode, byte sequence, byte[] data) =>
        Frame.Encode(Frame.RequestFlags, opcode, [sequence, .. data]);

    private static byte[] Reply(byte opcode, byte sequence, byte[] data) =>
        Frame.Encode(Frame.ReplyFlags, opcode, [0x00, sequence, .. data]);

    [System.Diagnostics.CodeAnalysis.DoesNotReturn]
    private void Fail(string message)
    {
        _state = State.Failed;
        throw new AuthException(message);
    }
}
