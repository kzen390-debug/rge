use rge_testkit::{run_stress_benchmark, BenchConfig};

#[test]
fn stress_benchmark_200_sprites_100_bodies_is_deterministic() {
    let config = BenchConfig {
        sprite_count: 200,
        body_count: 100,
        ticks: 60,
        fixed_dt_hz: 60,
    };

    let run_a = run_stress_benchmark(&config).expect("first benchmark run should succeed");
    let run_b = run_stress_benchmark(&config).expect("second benchmark run should succeed");

    assert_eq!(run_a.sprite_count, 201); // 200 actors + 1 static floor
    assert_eq!(run_a.body_count, 100);
    assert_eq!(run_a.ticks, 60);
    assert_eq!(
        run_a.state_hash, run_b.state_hash,
        "200-sprite / 100-body stress scene must be bit-for-bit deterministic across runs"
    );
    assert!(
        run_a.project_load_ms <= run_a.target_load_ms,
        "Archive load exceeded 500ms budget: {:.2}ms",
        run_a.project_load_ms
    );
}
