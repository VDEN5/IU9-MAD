import 'dart:async';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'package:dart_eval/dart_eval.dart';

void main() => runApp(const MyApp());

class MyApp extends StatelessWidget {
  const MyApp({super.key});
  @override
  Widget build(BuildContext context) => MaterialApp(
    debugShowCheckedModeBanner: false,
    title: 'Future Visualizer',
    theme: ThemeData(useMaterial3: true, colorSchemeSeed: Colors.indigo),
    home: const ScenarioScreen(),
  );
}


enum TaskKind { print, delayPrint, microtaskPrint }

class ScenarioTask {
  final TaskKind kind;
  final String text;
  final int delayMs;

  ScenarioTask(this.kind, {this.text = 'Hello', this.delayMs = 1000});

  String get label {
    switch (kind) {
      case TaskKind.print:
        return 'print("$text")';
      case TaskKind.delayPrint:
        return 'Future.delayed(${delayMs}ms) → "$text"';
      case TaskKind.microtaskPrint:
        return 'Future.microtask → "$text"';
    }
  }
}


class CodeGenerator {
  static String generate(List<ScenarioTask> tasks) {
    final b = StringBuffer();
    b.writeln('void main() {');
    for (final t in tasks) {
      final s = _esc(t.text);
      switch (t.kind) {
        case TaskKind.print:
          b.writeln('  print("$s");');
        case TaskKind.delayPrint:
          b.writeln(
              '  Future.delayed(Duration(milliseconds: ${t.delayMs}), () => print("$s"));');
        case TaskKind.microtaskPrint:
          b.writeln('  Future.microtask(() => print("$s"));');
      }
    }
    b.writeln('}');
    return b.toString();
  }

  static String generateSyncOnly(List<ScenarioTask> tasks) {
    final b = StringBuffer();
    b.writeln('void main() {');
    for (final t in tasks) {
      if (t.kind == TaskKind.print) {
        b.writeln('  print("${_esc(t.text)}");');
      }
    }
    b.writeln('}');
    return b.toString();
  }

  static String _esc(String s) =>
      s.replaceAll(r'\', r'\\').replaceAll('"', r'\"');
}


class OutputLine {
  final int ms;
  final String text;
  OutputLine(this.ms, this.text);
}

class EvalResult {
  final String code;
  final List<OutputLine> output;
  final String? error;
  EvalResult(this.code, this.output, this.error);
}

class EvalService {
  static Future<EvalResult> run(List<ScenarioTask> tasks) async {
    final fullCode = CodeGenerator.generate(tasks);
    final syncCode = CodeGenerator.generateSyncOnly(tasks);
    final output = <OutputLine>[];
    final sw = Stopwatch()..start();
    String? error;

    try {
      final compiler = Compiler();
      final program = compiler.compile({
        'main': {'main.dart': syncCode},
      });
      final runtime = Runtime(ByteData.sublistView(program.write()));

      runZoned(
            () {
          runtime.executeLib('package:main/main.dart', 'main');
        },
        zoneSpecification: ZoneSpecification(
          print: (self, parent, zone, line) {
            output.add(OutputLine(sw.elapsedMilliseconds, line));
          },
        ),
      );
    } catch (e) {
      error = e.toString();
    }

    final futures = <Future<void>>[];
    for (final t in tasks) {
      if (t.kind == TaskKind.microtaskPrint) {
        futures.add(Future.microtask(() {
          output.add(OutputLine(sw.elapsedMilliseconds, t.text));
        }));
      } else if (t.kind == TaskKind.delayPrint) {
        futures.add(Future.delayed(Duration(milliseconds: t.delayMs), () {
          output.add(OutputLine(sw.elapsedMilliseconds, t.text));
        }));
      }
    }
    if (futures.isNotEmpty) {
      await Future.wait(futures);
    }

    return EvalResult(fullCode, output, error);
  }
}

class ScenarioScreen extends StatefulWidget {
  const ScenarioScreen({super.key});
  @override
  State<ScenarioScreen> createState() => _ScenarioScreenState();
}

class _ScenarioScreenState extends State<ScenarioScreen> {
  final List<ScenarioTask> _tasks = [];
  EvalResult? _result;
  bool _running = false;

  Future<void> _run() async {
    setState(() => _running = true);
    final r = await EvalService.run(_tasks);
    setState(() {
      _result = r;
      _running = false;
    });
  }

  Future<void> _addTask() async {
    TaskKind kind = TaskKind.print;
    final textCtrl = TextEditingController(text: 'Hello');
    final delayCtrl = TextEditingController(text: '1000');

    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Новая задача'),
        content: StatefulBuilder(
          builder: (ctx, setS) => Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              DropdownButton<TaskKind>(
                value: kind,
                isExpanded: true,
                items: const [
                  DropdownMenuItem(
                      value: TaskKind.print, child: Text('print (sync)')),
                  DropdownMenuItem(
                      value: TaskKind.delayPrint,
                      child: Text('Future.delayed (event)')),
                  DropdownMenuItem(
                      value: TaskKind.microtaskPrint,
                      child: Text('Future.microtask')),
                ],
                onChanged: (v) => setS(() => kind = v!),
              ),
              TextField(
                controller: textCtrl,
                decoration: const InputDecoration(labelText: 'Текст'),
              ),
              if (kind == TaskKind.delayPrint)
                TextField(
                  controller: delayCtrl,
                  keyboardType: TextInputType.number,
                  decoration: const InputDecoration(labelText: 'Задержка, мс'),
                ),
            ],
          ),
        ),
        actions: [
          TextButton(
              onPressed: () => Navigator.pop(ctx, false),
              child: const Text('Отмена')),
          FilledButton(
              onPressed: () => Navigator.pop(ctx, true),
              child: const Text('Добавить')),
        ],
      ),
    );

    if (ok == true) {
      setState(() {
        _tasks.add(ScenarioTask(kind,
            text: textCtrl.text,
            delayMs: int.tryParse(delayCtrl.text) ?? 1000));
        _result = null;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Future Visualizer')),
      floatingActionButton: FloatingActionButton(
        onPressed: _addTask,
        child: const Icon(Icons.add),
      ),
      body: Column(
        children: [
          Expanded(
            flex: 2,
            child: _tasks.isEmpty
                ? const Center(child: Text('Добавь задачи кнопкой +'))
                : ListView.builder(
              itemCount: _tasks.length,
              itemBuilder: (_, i) => ListTile(
                leading: const Icon(Icons.bolt),
                title: Text(_tasks[i].label),
                trailing: IconButton(
                  icon: const Icon(Icons.delete),
                  onPressed: () => setState(() {
                    _tasks.removeAt(i);
                    _result = null;
                  }),
                ),
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.all(8),
            child: FilledButton.icon(
              onPressed: _running || _tasks.isEmpty ? null : _run,
              icon: const Icon(Icons.play_circle),
              label: Text(
                  _running ? 'Выполняется...' : 'Сгенерировать и выполнить'),
            ),
          ),
          if (_result != null)
            Expanded(
              flex: 5,
              child: SingleChildScrollView(
                padding: const EdgeInsets.all(12),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const Text('Сгенерированный Dart-код:',
                        style: TextStyle(fontWeight: FontWeight.bold)),
                    Container(
                      width: double.infinity,
                      margin: const EdgeInsets.only(top: 4, bottom: 12),
                      padding: const EdgeInsets.all(8),
                      color: Colors.grey.shade100,
                      child: SelectableText(_result!.code,
                          style: const TextStyle(fontFamily: 'monospace')),
                    ),
                    const Text('Вывод:',
                        style: TextStyle(fontWeight: FontWeight.bold)),
                    const SizedBox(height: 6),
                    if (_result!.error != null)
                      Text('Ошибка: ${_result!.error}',
                          style: const TextStyle(color: Colors.red))
                    else if (_result!.output.isEmpty)
                      const Text(
                        'Вывод пуст. Проверь, добавил ли ты хотя бы одну задачу.',
                        style: TextStyle(color: Colors.black54),
                      )
                    else
                      ..._result!.output.map(
                            (l) => Container(
                          width: double.infinity,
                          margin: const EdgeInsets.symmetric(vertical: 2),
                          padding: const EdgeInsets.symmetric(
                              horizontal: 8, vertical: 6),
                          color: Colors.blue.shade50,
                          child: Text(
                            '+${l.ms}ms  > ${l.text}',
                            style: const TextStyle(fontFamily: 'monospace'),
                          ),
                        ),
                      ),
                  ],
                ),
              ),
            ),
        ],
      ),
    );
  }
}