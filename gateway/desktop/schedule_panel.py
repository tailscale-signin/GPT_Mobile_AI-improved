"""Windows operator view of schedules processed by the Gateway service."""
from datetime import datetime
from pathlib import Path
import json
import queue
import sqlite3
import threading
import tkinter as tk
import webbrowser
from desktop.window_lifecycle import WindowCallbacks
from tkinter import filedialog, ttk

from v14.operator_schedule import OperatorSchedule
from v14.scheduled_publications import KIND, source_url
from v14.scheduled_validation import KIND as TEST_KIND
from v14.scheduled_engineering_reads import KINDS, PR_KIND, SUITE_KIND


def show_schedules(parent, root):
    window = tk.Toplevel(parent)
    window.title('Scheduled work')
    callbacks = WindowCallbacks(window)
    store = OperatorSchedule(Path(root) / 'data')
    body = ttk.Frame(window, padding=12)
    body.pack(fill='both', expand=True)
    title, kind, delay, period = (tk.StringVar(window, value=value) for value in ('', 'Reminder', '5', '0'))
    query = tk.StringVar(window)
    for index, (label, value) in enumerate((('Task name', title), ('Action', kind), ('Due in minutes', delay), ('Repeat every hours (0 = once)', period))):
        ttk.Label(body, text=label).grid(row=index, column=0, sticky='w')
        field = ttk.Combobox(body, textvariable=value, state='readonly', values=('Reminder', 'Check saved job storage', KIND, TEST_KIND, *KINDS)) if value is kind else ttk.Entry(body, textvariable=value)
        field.grid(row=index, column=1, sticky='ew')
    query_label = ttk.Label(body, text='Public search words sent to Crossref')
    query_field = ttk.Entry(body, textvariable=query)
    query_label.grid(row=4, column=0, sticky='w')
    query_field.grid(row=4, column=1, sticky='ew')
    engineering = ttk.Frame(body)
    engineering.grid(row=5, column=0, columnspan=3, sticky='ew')
    pull_number, branch, suite = tk.StringVar(window), tk.StringVar(window), tk.StringVar(window, value='TESTS')
    target_fields = []
    for index, (label, variable) in enumerate((('Pull request number', pull_number), ('Branch (blank selects current default)', branch), ('Saved suite purpose', suite))):
        label_widget = ttk.Label(engineering, text=label)
        label_widget.grid(row=index, column=0, sticky='w')
        field = ttk.Combobox(engineering, textvariable=variable, values=('TESTS', 'BENCHMARKS'), state='readonly') if variable is suite else ttk.Entry(engineering, textvariable=variable)
        field.grid(row=index, column=1, sticky='ew')
        target_fields.append((label_widget, field))
    help_text = tk.StringVar(window)
    ttk.Label(engineering, textvariable=help_text, wraplength=650).grid(row=3, column=0, columnspan=2, sticky='w')
    engineering.columnconfigure(1, weight=1)
    def enable_query(*_):
        if kind.get() in (KIND, TEST_KIND, *KINDS):
            query_label.configure(text='Repository owner/name' if kind.get() in KINDS else 'Approved repository (tests run on mirror HEAD)' if kind.get() == TEST_KIND else 'Public search words sent to Crossref')
            query_label.grid()
            query_field.grid()
        else:
            query_label.grid_remove()
            query_field.grid_remove()
        if kind.get() in KINDS:
            engineering.grid()
            visible = (kind.get() == PR_KIND, kind.get() not in (PR_KIND, SUITE_KIND), kind.get() == SUITE_KIND)
            for widgets, show in zip(target_fields, visible):
                for widget in widgets:
                    widget.grid() if show else widget.grid_remove()
            help_text.set('Uses the selected Gateway GitHub account and rechecks repository access on every run. ' +
                          ('Runs only the already-saved validation commands at the local mirror HEAD, with network disabled. Policy changes require a new schedule.' if kind.get() == SUITE_KIND else
                           'Observations stay local. This schedule cannot change files, issues, pull requests or releases. Security monitoring reads alert metadata without secret values.'))
        else:
            engineering.grid_remove()
    kind.trace_add('write', enable_query)
    enable_query()
    table = ttk.Treeview(body, columns=('name', 'state', 'due', 'last', 'result', 'unread'), show='headings', height=8)
    for col, label in zip(table['columns'], ('Task', 'State', 'Next occurrence', 'Last occurrence', 'Result', 'Unread')):
        table.heading(col, text=label)
        table.column(col, width=65 if col in ('state', 'unread') else 145)
    table.grid(row=7, column=0, columnspan=3, sticky='nsew')
    status = tk.StringVar(window)
    ttk.Label(body, textvariable=status).grid(row=8, column=0, columnspan=3, sticky='w')

    received = {}

    def refresh():
        selected = table.selection()
        try:
            rows = store.rows()
        except (OSError, sqlite3.Error):
            status.set('Schedule storage is unavailable.')
            return
        for item in table.get_children():
            table.delete(item)
        def stamp(value):
            return datetime.fromtimestamp(value).strftime('%Y-%m-%d %H:%M') if value else '—'
        current = {row['id']: (row['last_due'], row['result']) for row in rows}
        for row in rows:
            previous = received.get(row['id'])
            if previous and previous != current[row['id']] and (row['result'] == 'Reminder due' or (row['result'] or '').endswith((' new publication', ' new publications'))):
                window.bell()
            table.insert('', 'end', iid=row['id'], values=(row['title'], row['state'], stamp(row['due']), stamp(row['last_due']), row['result'] or '—', row['unread']))
        received.clear()
        received.update(current)
        if selected and table.exists(selected[0]):
            table.selection_set(selected[0])

    pending = False

    def background(action, completed):
        nonlocal pending
        if pending:
            status.set('Wait for the current schedule request to finish.')
            return
        pending = True
        results = queue.Queue(maxsize=1)
        status.set('Checking the selected account, repository and retained evidence…')
        def work():
            try:
                results.put((True, action()))
            except Exception as error:
                results.put((False, str(error)))
        def collect():
            nonlocal pending
            try:
                success, value = results.get_nowait()
            except queue.Empty:
                callbacks.schedule(100, collect)
                return
            pending = False
            if success:
                completed(value)
            else:
                status.set(value)
        threading.Thread(target=work, daemon=True, name='schedule-operator').start()
        callbacks.schedule(100, collect)

    def add():
        try:
            selected = kind.get()
            values = (title.get(), selected, int(delay.get()), int(period.get()), query.get())
            target = {'repository': query.get()} if selected in KINDS else None
            if selected == PR_KIND:
                target['pull_number'] = int(pull_number.get())
            elif selected == SUITE_KIND:
                target['suite'] = suite.get()
            elif selected in KINDS and branch.get().strip():
                target['branch'] = branch.get().strip()
        except (ValueError, TypeError) as error:
            status.set(str(error))
            return
        def saved(_):
            title.set('')
            query.set('')
            status.set('Scheduled on this Gateway under the verified original account and target.' if selected in KINDS else 'Scheduled on this Gateway.')
            refresh()
        background(lambda: store.add(*values, target=target), saved)

    def remove():
        if table.selection():
            try:
                store.remove(table.selection()[0])
            except (OSError, sqlite3.Error):
                status.set('Could not remove schedule.')
            refresh()

    def view_history():
        if not table.selection():
            return
        try:
            events = store.history(table.selection()[0])
        except (ValueError, sqlite3.Error):
            status.set('Schedule history is unavailable.')
            return
        if not events:
            status.set('No schedule activity has been recorded.')
            return
        dialog = tk.Toplevel(window)
        dialog.title('Schedule history')
        details = tk.Text(dialog, width=72, height=16, wrap='word')
        details.pack(fill='both', expand=True)
        for event in events:
            recorded = event['recorded_at']
            stamp = datetime.fromtimestamp(recorded).strftime('%Y-%m-%d %H:%M:%S') if recorded is not None else 'Time unavailable'
            details.insert('end', f"{stamp} · {event['status']}\n")
        details.configure(state='disabled')

    def view_results():
        selected = table.selection()
        if not selected:
            return
        key = selected[0]
        background(lambda: (store.publications(key), store.test_history(key), store.engineering_history(key)),
                   lambda value: show_results(key, *value))

    def show_results(key, records, checks, engineering):
        if engineering:
            dialog = tk.Toplevel(window)
            dialog.title('Engineering schedule observations')
            details = tk.Text(dialog, width=95, height=24, wrap='word')
            details.pack(fill='both', expand=True)
            details.insert('end', json.dumps(engineering, indent=2, ensure_ascii=False))
            details.configure(state='disabled')
            def export():
                due = engineering[0]['due']
                destination = filedialog.asksaveasfilename(parent=dialog, title='Save complete latest observation',
                    defaultextension='.json', initialfile='scheduled-observation-' + str(due) + '.json', filetypes=[('JSON evidence', '*.json')])
                if destination:
                    def save():
                        receipt = store.engineering_evidence(key, due)
                        Path(destination).write_text(json.dumps(receipt, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
                    background(save, lambda _: status.set('Complete schedule evidence saved.'))
            ttk.Button(dialog, text='Save complete latest observation…', command=export).pack(anchor='w')
            return
        if checks:
            dialog = tk.Toplevel(window)
            dialog.title('Repository test receipts')
            details = tk.Text(dialog, width=90, height=20, wrap='word')
            details.pack(fill='both', expand=True)
            for due, receipt in checks:
                when = datetime.fromtimestamp(due).strftime('%Y-%m-%d %H:%M')
                details.insert('end', f"{when} · {receipt['status']}\n{receipt['source_sha']}\n")
                for index, command in enumerate(receipt['commands'], 1):
                    details.insert('end', f"Command {index} · exit {command['exit_code']} · {command['elapsed_ms']} ms\nOutput SHA-256  {command['output_sha256']}\n")
                details.insert('end', '\n')
            details.configure(state='disabled')
            return
        if not records:
            status.set('This schedule has no saved sources or test receipts yet.')
            return
        dialog = tk.Toplevel(window)
        dialog.title('Latest Crossref metadata')
        for item in records:
            url = source_url(item['doi'])
            if url:
                ttk.Button(dialog, text=item['title'] + '\n' + item['doi'], command=lambda link=url: webbrowser.open(link)).pack(anchor='w', fill='x')

    def poll():
        refresh()
        callbacks.schedule(15000, poll)

    def show_alerts():
        if not table.selection():
            return
        key = table.selection()[0]
        try:
            notices = store.notices(key)
        except sqlite3.Error:
            status.set('Alerts are unavailable.')
            return
        if not notices:
            status.set('No unread alerts for this schedule.')
            return
        dialog = tk.Toplevel(window)
        dialog.title('Schedule alerts')
        history = tk.Text(dialog, width=72, height=12, wrap='word')
        history.pack(fill='both', expand=True)
        for notice in notices:
            stamp = datetime.fromtimestamp(notice['due']).strftime('%Y-%m-%d %H:%M')
            history.insert('end', f"{stamp} · {notice['message']}\n")
        history.configure(state='disabled')
        def acknowledge():
            try:
                store.acknowledge(key, notices[0]['due'])
            except sqlite3.Error:
                status.set('Could not mark the alerts as read.')
                return
            dialog.destroy()
            refresh()
        ttk.Button(dialog, text='Mark displayed alerts as read', command=acknowledge).pack()

    def cancel_selected():
        if table.selection():
            key = table.selection()[0]
            row = next((row for row in store.rows() if row['id'] == key), None)
            if row:
                try:
                    store.cancel(key, row['revision'])
                    status.set('Cancellation requested; the original worker will retain its final cancellation state.')
                except (ValueError, sqlite3.Error) as error:
                    status.set(str(error))
                refresh()

    ttk.Button(body, text='Schedule', command=add).grid(row=6, column=0)
    ttk.Button(body, text='Remove selected', command=remove).grid(row=6, column=1)
    ttk.Button(body, text='View results…', command=view_results).grid(row=6, column=2)
    ttk.Button(body, text='Run history…', command=view_history).grid(row=9, column=1, sticky='w')
    ttk.Button(body, text='Read alerts…', command=show_alerts).grid(row=9, column=0, sticky='w')
    ttk.Button(body, text='Cancel selected work', command=cancel_selected).grid(row=9, column=2, sticky='w')
    body.columnconfigure(1, weight=1)
    body.rowconfigure(7, weight=1)
    poll()
