// SPDX-License-Identifier: GPL-3.0
// 仅从已配对的耳机读取电量。父进程关闭输入管道时释放蓝牙会话。
global using System;
global using System.IO;
global using System.Linq;
global using System.Collections.Generic;
global using System.Threading;
global using System.Threading.Tasks;
using BudsTray.Core.Protocol;
using BudsTray.Core.Transport;
using BudsTray.Core.Session;
using System.Security.Cryptography;

static class Reader {
    static int Encode(BatteryLevel? value) => value is { } b ? b.Percent + (b.Charging ? 128 : 0) : -1;
    static void Report(BatteryLevels? levels) {
        if (levels == null) return;
        Console.WriteLine($"{Encode(levels.Left)} {Encode(levels.Right)} {Encode(levels.Case)}");
    }

    static async Task Main(string[] args) {
        try {
            var address = Convert.ToUInt64(args[0], 16);
            using var deadline = new CancellationTokenSource(10000);
            await using var session = await BudsSession.OpenAsync(new BluetoothSocketTransport(address),
                RandomNumberGenerator.GetBytes, TimeSpan.FromSeconds(6), deadline.Token);
            session.Notice += frame => Report(TargetInfo.ParseBatteryNotice(frame));
            var closed = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            session.Closed += _ => closed.TrySetResult(true);
            var stop = Task.Run(() => Console.ReadLine());
            while (!session.IsClosed) {
                // 从请求发起时计时，等待回复期间同步计时，始终串行使用同一会话。
                var tick = Task.Delay(1000);
                var reply = await session.RequestAsync(TargetInfo.Opcode, TargetInfo.RequestAll,
                    TimeSpan.FromSeconds(3), CancellationToken.None);
                if (reply.Status != 0) return;
                Report(TargetInfo.ParseFields(reply.Data).Battery);
                if (stop.IsCompleted || closed.Task.IsCompleted) return;
                if (await Task.WhenAny(stop, closed.Task, tick) != tick) return;
            }
        } catch (Exception error) {
            Console.Error.WriteLine("Buds: " + error.Message);
            Environment.ExitCode = 1;
        }
    }
}
