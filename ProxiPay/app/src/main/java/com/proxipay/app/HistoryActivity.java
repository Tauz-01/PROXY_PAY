package com.proxipay.app;

import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

public class HistoryActivity extends AppCompatActivity {

    private RecyclerView rv;
    private TextView tvEmpty;
    private TextView[] tabs;
    private List<Store.Txn> all;
    private int currentTab = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        rv = findViewById(R.id.rvHistory);
        rv.setLayoutManager(new LinearLayoutManager(this));
        tvEmpty = findViewById(R.id.tvEmpty);
        all = Store.getTxns(this);

        tabs = new TextView[]{findViewById(R.id.tabAll), findViewById(R.id.tabIn), findViewById(R.id.tabOut)};
        for (int i = 0; i < tabs.length; i++) {
            final int index = i;
            tabs[i].setOnClickListener(v -> select(index));
        }
        select(0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        all = Store.getTxns(this);
        select(currentTab);
        Sync.refresh(this, (online, error) -> {
            if (isFinishing() || isDestroyed()) return;
            if (online) {
                all = Store.getTxns(this);
                select(currentTab);
            }
        });
    }

    private void select(int index) {
        currentTab = index;
        for (int i = 0; i < tabs.length; i++) {
            boolean on = i == index;
            tabs[i].setBackgroundResource(on ? R.drawable.bg_tab_selected : 0);
            tabs[i].setTextColor(on ? 0xFFFFFFFF : 0xFFB0B3D6);
        }
        List<Store.Txn> shown = new ArrayList<>();
        for (Store.Txn t : all) {
            if (index == 0 || (index == 1 && "ADD".equals(t.type)) || (index == 2 && "PAY".equals(t.type))) {
                shown.add(t);
            }
        }
        rv.setAdapter(new HistoryAdapter(shown));
        tvEmpty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
    }
}
