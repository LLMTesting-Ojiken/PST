#!/usr/bin/env bash
# 手搓构建（不走 autotools，避免装 autoconf/automake/boost）
# 依赖：c++ 编译器 + libsqlite3（macOS: brew install sqlite；Linux: apt install libsqlite3-dev）
set -e
cd "$(dirname "$0")"
CXX=${CXX:-c++}

DEFAULT_SQLITE_CFLAGS=""
DEFAULT_SQLITE_LIBS="-lsqlite3"
if [ -d /opt/homebrew/opt/sqlite ]; then
  DEFAULT_SQLITE_CFLAGS="-I/opt/homebrew/opt/sqlite/include"
  DEFAULT_SQLITE_LIBS="-L/opt/homebrew/opt/sqlite/lib -lsqlite3"
fi
SQLITE_CFLAGS=${SQLITE_CFLAGS-$DEFAULT_SQLITE_CFLAGS}
SQLITE_LIBS=${SQLITE_LIBS-$DEFAULT_SQLITE_LIBS}

$CXX -std=c++17 -O2 -include sstream -include vector -include string -Dfuzz_test -DHAVE_LIBSQLITE3 $SQLITE_CFLAGS -I. \
  relmodel.cc schema.cc dut.cc sqlite.cc random.cc prod.cc grammar.cc log.cc dump.cc \
  impedance.cc dbms_info.cc general_process.cc exam_stats.cc qcn.cc \
  qcn_tester/qcn_tester.cc qcn_tester/qcn_select_tester.cc qcn_tester/qcn_update_tester.cc \
  qcn_tester/qcn_cte_tester.cc qcn_tester/qcn_delete_tester.cc qcn_tester/qcn_insert_select_tester.cc \
  value_expr/atomic_subselect.cc value_expr/window_function.cc value_expr/value_expr.cc \
  value_expr/coalesce.cc value_expr/funcall.cc value_expr/win_func_using_exist_win.cc \
  value_expr/binop_expr.cc value_expr/const_expr.cc value_expr/case_expr.cc \
  value_expr/win_funcall.cc value_expr/printed_expr.cc value_expr/column_reference.cc \
  value_expr/bool_expr/comp_subquery.cc value_expr/bool_expr/not_expr.cc \
  value_expr/bool_expr/like_op.cc value_expr/bool_expr/between_op.cc \
  value_expr/bool_expr/null_predicate.cc value_expr/bool_expr/bool_expr.cc \
  value_expr/bool_expr/exists_predicate.cc value_expr/bool_expr/const_bool.cc \
  value_expr/bool_expr/in_query.cc value_expr/bool_expr/bool_binop/distinct_pred.cc \
  value_expr/bool_expr/bool_binop/bool_term.cc value_expr/bool_expr/bool_binop/bool_binop.cc \
  value_expr/bool_expr/bool_binop/comparison_op.cc \
  $SQLITE_LIBS -o eet
echo "built: $(pwd)/eet"
