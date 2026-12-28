#include "config.h"
#include <cerrno>
#include <map>
#include <iostream>
#include "dbms_info.hh"
#include "general_process.hh"
#include "exam_stats.hh"

#ifdef __APPLE__
#include <execinfo.h>
#include <signal.h>
#include <unistd.h>
static void eet_bt_handler(int sig) {
    void* bt[64];
    int n = backtrace(bt, 64);
    fprintf(stderr, "=== backtrace (signal %d) ===\n", sig);
    backtrace_symbols_fd(bt, n, 2);
    _exit(128 + sig);
}
#endif
#include "qcn_tester/qcn_tester.hh"
#include "qcn_tester/qcn_select_tester.hh"
#include "qcn_tester/qcn_update_tester.hh"
#include "qcn_tester/qcn_delete_tester.hh"
#include "qcn_tester/qcn_cte_tester.hh"
#include "qcn_tester/qcn_insert_select_tester.hh"

#include <thread>
#include <chrono>

#ifndef HAVE_BOOST_REGEX
#include <regex>
using std::regex;
using std::smatch;
using std::regex_match;
#else
#include <boost/regex.hpp>
using boost::regex;
using boost::smatch;
using boost::regex_match;
#endif

using namespace std;

#define DEFAULT_DB_TEST_TIME 50
// #define DB_RECORD_FILE "db_setup.sql"

unsigned long long test_start_timestamp_ms = 0;
unsigned long long dbms_execution_ms = 0;
int executed_test_num = 0;

void print_test_time_info() {
    auto now = get_cur_time_ms();
    double test_time_s = 1.0 * (now - test_start_timestamp_ms) / 1000;
    cout << "testing time: " << test_time_s << "s" << endl;
    double dbms_execution_s = 1.0 * dbms_execution_ms / 1000;
    cout << "DBMS execution time: " << dbms_execution_s << "s" << endl;
    double execution_percentage = 1.0 * dbms_execution_s / test_time_s;
    cout << "execution percentage: " <<  execution_percentage * 100 << "%" << endl;
    cout << "test throughput: " << 1.0 * executed_test_num / test_time_s << " tests/sec" << endl;
    return;
}

void print_output_to_file(multiset<vector<string>> &output, string filename)
{
    ofstream ofile(filename);
    for (auto& row : output) {
        for (auto& str : row) {
            ofile << str << " ";
        }
        ofile << "\n";
    }
    ofile.close();
}

void minimize_qcn_database(shared_ptr<qcn_tester> qcn,
                            string input_db_record_file,
                            string output_db_record_file,
                            multiset<vector<string>>* min_origin_output,
                            multiset<vector<string>>* min_qit_output)
{
    vector<string> stmt_queue;
    ifstream stmt_file(input_db_record_file);
    stringstream buffer;
    buffer << stmt_file.rdbuf();
    stmt_file.close();
    auto tmp_ignore_crash = qcn->ignore_crash;
    qcn->ignore_crash = true;

    string stmts(buffer.str());
    int old_off = 0;
    string seperate_label = ";\n";
    while (1) {
        auto new_off = stmts.find(seperate_label, old_off);
        if (new_off == string::npos)
            break;

        auto each_sql = stmts.substr(old_off, new_off - old_off); // not include the seperate_label
        old_off = new_off + seperate_label.size();

        stmt_queue.push_back(each_sql + ";");
    }

    for (int i = stmt_queue.size() - 1; i >= 0; i--) {
        // remove one stmt
        auto removed_stmt = stmt_queue[i];
        stmt_queue.erase(stmt_queue.begin() + i);
        cout << "-----------------" << endl;
        cout << "trying to remove stmt: " << removed_stmt << endl;

        shared_ptr<dut_base> dut;
        while (1) {
            try {
                dut = dut_setup(qcn->tested_dbms_info);
                dut->reset();
                break;
            } catch (exception& e) { // server might be crashed by other test process
                cerr << "error: " << e.what() << endl;
                chrono::minutes duration(1);
                this_thread::sleep_for(duration);
                continue;
            }
        }

        // feed the database with stmts
        int new_stmt_num = stmt_queue.size();
        bool trigger_error = false;
        for (int j = 0; j < new_stmt_num; j++) {
            try {
                dut->test(stmt_queue[j]);
            } catch (exception& e) {
                trigger_error = true;
                break;
            }
        }
        if (trigger_error) {
            // trigger error, add the stmt back
            stmt_queue.insert(stmt_queue.begin() + i, removed_stmt);
            continue;
        }

        while (1) {
            try {
                dut->backup();
                break;
            } catch (exception& e) { // server might be crashed by other test process
                cerr << "error: " << e.what() << endl;
                chrono::minutes duration(1);
                this_thread::sleep_for(duration);
                continue;
            }
        }

        // check whether the bug still exists
        bool no_trigger_bug = true;
        trigger_error = false;
        try {
            no_trigger_bug = qcn->qcn_test_without_initialization();
        } catch (exception& e) {
            trigger_error = true;
            continue;
        }

        if (trigger_error == false && no_trigger_bug == false) {
            cout << "successfully remove the stmt" << endl;
            if (min_origin_output)
                *min_origin_output = qcn->original_query_result;
            if (min_qit_output)
                *min_qit_output = qcn->qit_query_result;
            cout << "-----------------" << endl;
            continue;
        }

        // bug disapper, add the stmt back
        stmt_queue.insert(stmt_queue.begin() + i, removed_stmt);
    }

    // save the minimized database file
    ofstream new_stmt_file(output_db_record_file);
    for (int i = 0; i < stmt_queue.size(); i++) {
        new_stmt_file << stmt_queue[i] << endl;
    }
    new_stmt_file.close();

    qcn->ignore_crash = tmp_ignore_crash;

    return;
}

int cpu_affinity = -1;

static volatile sig_atomic_t active_round_group = 0;

static void stop_experiment(int signal_num) {
    if (active_round_group > 0)
        kill(-active_round_group, SIGKILL);
    _exit(128 + signal_num);
}

int main(int argc, char *argv[]) {
    test_start_timestamp_ms = get_cur_time_ms();

    // analyze the options
    map<string,string> options;
    regex optregex("--\
(help|db-test-num|db-table-num|seed|cpu-affinity|round-timeout-sec|duration-sec|snapshot-sec|keep-going|\
ignore-crash|\
sqlite|\
postgres-db|postgres-port|postgres-path|\
cockroach-db|cockroach-port|cockroach-host|\
yugabyte-db|yugabyte-port|yugabyte-host|\
clickhouse-db|clickhouse-port|\
tidb-db|tidb-port|\
mysql-db|mysql-port|\
oceanbase-db|oceanbase-port|oceanbase-host)(?:=((?:.|\n)*))?");

    for(char **opt = argv + 1 ;opt < argv + argc; opt++) {
        smatch match;
        string s(*opt);
        if (regex_match(s, match, optregex)) {
            options[string(match[1])] = match[2];
        } else {
            cerr << "Cannot parse option: " << *opt << endl;
            options["help"] = "";
        }
    }

    if (options.count("help")) {
        cerr <<
        "    --postgres-db=connstr  Postgres database to send queries to, should used with --postgres-port" <<endl <<
        "    --postgres-port=int    Postgres server port number, should used with --postgres-db" <<endl <<
        "    --postgres-path=str    Postgres server instalation path (default is '/usr/local/pgsql')" <<endl <<
#ifdef HAVE_LIBSQLITE3
        "    --sqlite=URI           SQLite database to send queries to" << endl <<
#endif
#ifdef HAVE_LIBMYSQLCLIENT
        "    --mysql-db=constr      MySQL database to send queries to, should be used with mysql-port" << endl <<
        "    --mysql-port=int       MySQL server port number, should be used with mysql-db" << endl <<
        "    --tidb-db=constr   tidb database name to send queries to (should used with" << endl <<
        "    --tidb-port=int    tidb server port number" << endl <<
        "    --oceanbase-db=constr      OceanBase database name to send queries to " << endl <<
        "    --oceanbase-port=int       OceanBase server port number" << endl <<
        "    --oceanbase-host=constr    OceanBase server host address" << endl <<
#endif
        "    --clickhouse-db=constr    ClickHouse tested database" << endl <<
        "    --clickhouse-port=int     ClickHouse server port number" << endl <<
        "    --cockroach-db=constr       CockroachDB tested database" << endl <<
        "    --cockroach-port=int        CockroachDB server port number" << endl <<
        "    --cockroach-host=constr     CockroachDB server host address" << endl <<
        "    --yugabyte-db=constr       YugaByte tested database" << endl <<
        "    --yugabyte-port=int        YugaByte server port number" << endl <<
        "    --yugabyte-host=constr     YugaByte server host address" << endl <<
        "    --db-test-num=int      number of qcn tests for each generated database" << endl <<
        "    --db-table-num=int      number of tables for each generated database" << endl <<
        "    --seed=int             seed RNG with specified int instead of PID" << endl <<
        "    --round-timeout-sec=int  kill a round that runs longer than N seconds (default 300)" << endl <<
        "    --duration-sec=int     run for N seconds then print the final statistics and exit (0 = unbounded)" << endl <<
        "    --snapshot-sec=int     print a coverage/throughput snapshot every N seconds (0 = off)" << endl <<
        "    --keep-going           after saving a bug-triggering testcase, continue the campaign" << endl <<
        "    --cpu-affinity=int     set cpu affinity of qcn and its child process to specific CPU" << endl <<
        "    --ignore-crash         ignore crash bug, the fuzzer will not stop when it finds crash issues" << endl <<
        "    --help                 print available command line options and exit" << endl;
        return 0;
    }

    dbms_info d_info(options);
    cerr << "-------------Test Info------------" << endl;
    cerr << "Test DBMS: " << d_info.dbms_name << endl;
    cerr << "Test DBMS path: " << d_info.inst_path << endl;
    cerr << "Test database: " << d_info.test_db << endl;
    cerr << "Test port: " << d_info.test_port << endl;
    cerr << "Test host: " << d_info.host_addr << endl;
    cerr << "----------------------------------" << endl;

    int db_test_time = DEFAULT_DB_TEST_TIME;
    if (options.count("db-test-num") > 0)
        db_test_time = stoi(options["db-test-num"]);

    int table_num = 0;
    if (options.count("db-table-num") > 0)
        table_num = stoi(options["db-table-num"]);

    cpu_affinity = -1;
    if (options.count("cpu-affinity") > 0)
        cpu_affinity = stoi(options["cpu-affinity"]);

#ifdef __linux__
    if (cpu_affinity >= 0) {
        cpu_set_t cpuset;
        CPU_ZERO(&cpuset); // clear the CPU set
        CPU_SET(cpu_affinity, &cpuset);

        if (sched_setaffinity(0, sizeof(cpuset), &cpuset) < 0) {
            cerr << "Failed to set CPU affinity" << endl;
            exit(EXIT_FAILURE);
        }
    }
#endif

#ifdef __APPLE__
    if (getenv("EET_BT")) {
        signal(SIGSEGV, eet_bt_handler);
        signal(SIGABRT, eet_bt_handler);
    }
#endif

    int duration_sec = 0;
    if (options.count("duration-sec") > 0) duration_sec = stoi(options["duration-sec"]);
    int snapshot_sec = 0;
    if (options.count("snapshot-sec") > 0) snapshot_sec = stoi(options["snapshot-sec"]);
    exam_stats_init(duration_sec, snapshot_sec);
    if (options.count("keep-going") > 0) exam_stats->keep_going = 1;

    int round_timeout_s = 300;
    if (options.count("round-timeout-sec") > 0) round_timeout_s = stoi(options["round-timeout-sec"]);

    const int stop_signals[] = {SIGINT, SIGTERM, SIGHUP};
    sigset_t stop_mask;
    sigemptyset(&stop_mask);
    struct sigaction stop_action = {};
    stop_action.sa_handler = stop_experiment;
    sigemptyset(&stop_action.sa_mask);
    for (int sig : stop_signals) {
        sigaddset(&stop_mask, sig);
        if (sigaction(sig, &stop_action, nullptr) < 0) {
            perror("sigaction");
            exit(EXIT_FAILURE);
        }
    }
    int round = 0;
    while (!exam_stats_time_up()) {
        cerr << "round " << round << " ... " << endl;
        round++;
        // Publish the process group before a termination signal can run the handler.
        sigset_t previous_mask;
        if (sigprocmask(SIG_BLOCK, &stop_mask, &previous_mask) < 0) {
            perror("sigprocmask");
            exit(EXIT_FAILURE);
        }
        auto qcn_test_pid = fork();
        if (qcn_test_pid < 0) {
            perror("fork");
            exit(EXIT_FAILURE);
        }
        if (qcn_test_pid == 0) {
            if (setpgid(0, 0) < 0) {
                perror("setpgid");
                _exit(EXIT_FAILURE);
            }
            for (int sig : stop_signals)
                signal(sig, SIG_DFL);
            if (sigprocmask(SIG_SETMASK, &previous_mask, nullptr) < 0) {
                perror("sigprocmask");
                _exit(EXIT_FAILURE);
            }
            exam_stats->count_enabled = 1;
            exam_stats->ctor_first = 0;

#ifdef __linux__
            cerr << "running on CPU core " << sched_getcpu() << " ... " << endl;
#endif

            // seed must set in the child process, otherwise the child always generate the same statement
            // smith::rng.seed(options.count("seed") ? stoi(options["seed"]) : time(NULL));
            random_device rd;
            auto rand_seed = rd();
            // rand_seed = 212331246;
            cerr << "random seed: " << rand_seed << " ... " << endl;
            smith::rng.seed(rand_seed);

            // don't need to restart server
            // fork_if_server_closed(d_info);
            while (true) {
                try {
                    generate_database(d_info, table_num);
                    break;
                } catch (exception &e) { // if fails, just try again
                    string err = e.what();
                    bool expected = (err.find("expected error") != string::npos) || (err.find("timeout") != string::npos);
                    if (!expected) {
                        cerr << "unexpected error generated from generate_database: " << err << endl;
                        // cerr << "cannot save backup as generating db is not finished"<< endl;
                        abort(); // stop if trigger unexpected error
                    }
                    rand_seed = rd();
                    cerr << "random seed: " << rand_seed << " ... " << endl;
                    smith::rng.seed(rand_seed);
                    continue;
                }
            }
            cerr << "have generated db ... " << endl;
            print_test_time_info();

            auto db_schema = get_schema(d_info);
            for (int i = 0; i < db_test_time; i++) {
                if (exam_stats_time_up()) break;
                cerr << "[" << i << "]" << endl;
                shared_ptr<qcn_tester> qcn;
                int choices;
                if (db_schema->target_dbms == "clickhouse")
                    choices = 6; // clickhouse'update and delete sometimes undetermined
                else
                    choices = 12;

                exam_stats->count_enabled = 0;  // 构造期会反复探测/重试，不计入成功率
                exam_stats->ctor_first = 1;     // 本轮的首次 origin 尝试算进「一次成型」口径
                auto choice = dx(choices);
                if (choice <= 3) {
                    cerr << "qcn_select_tester" << endl;
                    qcn = make_shared<qcn_select_tester>(d_info, db_schema);
                }
                else if (choice <= 6) {
                    cerr << "qcn_cte_tester" << endl;
                    qcn = make_shared<qcn_cte_tester>(d_info, db_schema);
                }
                else if (choice <= 9) {
                    cerr << "qcn_update_tester" << endl;
                    qcn = make_shared<qcn_update_tester>(d_info, db_schema);
                }
                else {
                // else if (choice <= 12) {
                    cerr << "qcn_delete_tester" << endl;
                    qcn = make_shared<qcn_delete_tester>(d_info, db_schema);
                }
                if (options.count("ignore-crash") > 0) {
                    qcn->ignore_crash = true;
                }

                exam_stats->count_enabled = 1;
                exam_stats->rounds++;
                cerr << "start test" << endl;
                bool round_pass = qcn->qcn_test();
                if (round_pass) exam_stats->rounds_ok++;
                if (round_pass == false) {
                    cerr << "LOGIC BUG!!! DBMS produces incorrect results" << endl;
                    save_backup_file(".", d_info);
                    qcn->save_testcase("origin");
                    exam_stats->bugs++;
                    if (exam_stats->keep_going) {
                        continue;  // 记录后继续跑，成功率统计不中断
                    }
                    cerr << "minimizing ..." << endl << endl;
                    qcn->minimize_testcase();
                    cerr << endl << endl << "done" << endl;

                    qcn->qcn_test_without_initialization(); // get latest results
                    qcn->save_testcase("minimized");

                    // cerr << "origin output:" << endl;
                    // qcn->print_stmt_output(qcn->original_query_result);
                    // cerr << "qit output:" << endl;
                    // qcn->print_stmt_output(qcn->qit_query_result);
                    // qcn->print_origin_qit_difference();

                    // reduce database
                    multiset<vector<string>> min_origin_result = qcn->original_query_result;
                    multiset<vector<string>> min_qit_result = qcn->qit_query_result;
                    minimize_qcn_database(qcn, DB_RECORD_FILE,
                                            "minimized/" + string(DB_RECORD_FILE),
                                            &min_origin_result,
                                            &min_qit_result);
                    print_output_to_file(min_origin_result, "minimized/origin.out");
                    print_output_to_file(min_qit_result, "minimized/qit.out");
                    exit(EXIT_FAILURE);
                }
                executed_test_num ++;
                print_test_time_info();
                // // used for checking statement results
                // cerr << "qit_query_result: " << endl;
                // for (auto& row : qcn->qit_query_result) {
                //     for (auto& item : row)
                //         cerr << item << " ";
                //     cerr << endl;
                // }
                // exit(EXIT_FAILURE);
            }
            exam_stats->completed_dbms_execution_ms = dbms_execution_ms;
            exit(EXIT_SUCCESS);
        }

        // Either side may run first. The group includes the round's SQLite children.
        if (setpgid(qcn_test_pid, qcn_test_pid) < 0 && errno != ESRCH) {
            perror("setpgid");
            kill(qcn_test_pid, SIGKILL);
            exit(EXIT_FAILURE);
        }
        active_round_group = qcn_test_pid;
        if (sigprocmask(SIG_SETMASK, &previous_mask, nullptr) < 0) {
            perror("sigprocmask");
            stop_experiment(SIGTERM);
        }

        int status;
        const auto round_deadline = chrono::steady_clock::now() + chrono::seconds(round_timeout_s);
        pid_t res;
        while ((res = waitpid(qcn_test_pid, &status, WNOHANG)) != qcn_test_pid) {
            if (res < 0) {
                if (errno == EINTR) continue;
                perror("waitpid");
                exit(EXIT_FAILURE);
            }
            if (chrono::steady_clock::now() >= round_deadline) {
                cerr << "[watchdog] round exceeded " << round_timeout_s << "s, kill process group " << qcn_test_pid << endl;
                if (kill(-qcn_test_pid, SIGKILL) < 0 && errno != ESRCH) {
                    perror("kill");
                    exit(EXIT_FAILURE);
                }
                do {
                    res = waitpid(qcn_test_pid, &status, 0);
                } while (res < 0 && errno == EINTR);
                if (res < 0) {
                    perror("waitpid");
                    exit(EXIT_FAILURE);
                }
                exam_stats->bugs++;
                break;
            }
            usleep(100000);
        }
        const bool completed = WIFEXITED(status) && WEXITSTATUS(status) == EXIT_SUCCESS;
        if (!completed && kill(-qcn_test_pid, SIGKILL) < 0 && errno != ESRCH) {
            perror("kill round process group");
            exit(EXIT_FAILURE);
        }
        active_round_group = 0;
        if (WIFEXITED(status) && WEXITSTATUS(status) == EXIT_FAILURE) {
            cerr << "trigger a logic bug!! abort" << endl;
            abort();
        }
        if (completed) {
            dbms_execution_ms = exam_stats->completed_dbms_execution_ms;
        } else {
            if (WIFSIGNALED(status)) {
                auto signal_num = WTERMSIG(status);
                cerr << "round child terminated by signal " << signal_num
                     << " (" << strsignal(signal_num) << ")" << endl;
            } else {
                cerr << "round child exited with status " << WEXITSTATUS(status) << endl;
            }
            if (options.count("ignore-crash") > 0) {
                // 长跑模式下 SQLite 是进程内库，子进程崩溃不影响下一轮，缩短等待
                chrono::seconds duration(exam_stats->duration_sec > 0 ? 2 : 60);
                this_thread::sleep_for(duration);
                cerr << "sleep over, restart testing" << endl;
            }
            else
                abort();
        }
        executed_test_num = executed_test_num + db_test_time;
        print_test_time_info();
        cerr << "done" << endl;
    }

    exam_stats_final();
    return 0;
}
