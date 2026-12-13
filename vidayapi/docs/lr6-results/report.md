# ЛР6 — сводный отчёт по ресурсам (трассировка и логирование)

Сформирован: 2026-12-05T15:50:35.791552Z

## 1. Все прогоны

| run | сценарий | вариант | запросов | RPS | p95, мс | CPU API median, % | RAM API median, MiB | спанов | спанов/с |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|
| lr6-final-ramp-off-default | ramp | off-default | 25710 | 214.8 | 1351.4 | 100.0 | 488.6 | 0 | 0.0 |
| lr6-final-ramp-off-extended | ramp | off-extended | 23630 | 197.1 | 1374.4 | 100.0 | 466.5 | 0 | 0.0 |
| lr6-final-ramp-on-default | ramp | on-default | 25590 | 213.5 | 1353.9 | 100.0 | 482.4 | 138096 | 964.0 |
| lr6-final-ramp-on-extended | ramp | on-extended | 23900 | 200.0 | 1323.4 | 100.0 | 484.1 | 129079 | 901.6 |
| lr6-final-smoke-off-default | smoke | off-default | 5210 | 174.9 | 587.1 | 57.6 | 445.9 | 0 | 0.0 |
| lr6-final-smoke-off-extended | smoke | off-extended | 5480 | 183.0 | 574.7 | 53.9 | 462.9 | 0 | 0.0 |
| lr6-final-smoke-on-default | smoke | on-default | 5630 | 187.5 | 565.0 | 77.1 | 454.6 | 32100 | 601.0 |
| lr6-final-smoke-on-extended | smoke | on-extended | 5520 | 185.6 | 578.9 | 82.7 | 455.2 | 31307 | 592.2 |
| lr6-final-soak-10pct-off-default | soak-10pct | off-default | 15140 | 168.1 | 901.4 | 100.0 | 478.7 | 0 | 0.0 |
| lr6-final-soak-10pct-off-extended | soak-10pct | off-extended | 15090 | 168.8 | 883.1 | 100.0 | 484.0 | 0 | 0.0 |
| lr6-final-soak-10pct-on-default | soak-10pct | on-default | 15180 | 167.9 | 896.6 | 100.0 | 474.0 | 83855 | 744.9 |
| lr6-final-soak-10pct-on-extended | soak-10pct | on-extended | 14990 | 166.4 | 907.9 | 100.0 | 595.6 | 82999 | 722.2 |
| lr6-final-soak-20pct-off-default | soak-20pct | off-default | 14090 | 156.4 | 907.4 | 100.0 | 473.2 | 0 | 0.0 |
| lr6-final-soak-20pct-off-extended | soak-20pct | off-extended | 13930 | 154.0 | 876.3 | 100.0 | 494.0 | 0 | 0.0 |
| lr6-final-soak-20pct-on-default | soak-20pct | on-default | 13660 | 151.7 | 904.0 | 100.0 | 487.5 | 76917 | 686.4 |
| lr6-final-soak-20pct-on-extended | soak-20pct | on-extended | 13850 | 153.2 | 882.1 | 100.0 | 475.3 | 77742 | 690.6 |
| lr6-final-soak-off-default | soak | off-default | 17700 | 197.8 | 844.3 | 100.0 | 482.0 | 0 | 0.0 |
| lr6-final-soak-off-extended | soak | off-extended | 17430 | 194.6 | 851.0 | 100.0 | 475.7 | 0 | 0.0 |
| lr6-final-soak-on-default | soak | on-default | 17640 | 196.2 | 852.1 | 100.0 | 473.0 | 95385 | 839.4 |
| lr6-final-soak-on-extended | soak | on-extended | 17400 | 193.7 | 884.3 | 100.0 | 484.1 | 94320 | 845.3 |
| lr6-final-stress-off-default | stress | off-default | 6230 | 198.5 | 1534.3 | 100.0 | 489.1 | 0 | 0.0 |
| lr6-final-stress-off-extended | stress | off-extended | 5880 | 195.3 | 1325.0 | 100.0 | 486.2 | 0 | 0.0 |
| lr6-final-stress-on-default | stress | on-default | 6050 | 200.4 | 1542.2 | 97.6 | 477.6 | 74002 | 802.2 |
| lr6-final-stress-on-extended | stress | on-extended | 5870 | 187.7 | 1455.0 | 100.0 | 481.5 | 70928 | 779.5 |

## 2. Различия относительно `off-default`

| сценарий | ΔCPU (трассировка) | ΔRAM MiB (трассировка) | ΔRPS % | Δp95 % | ΔCPU (расш. логи) | ΔRAM MiB (расш. логи) |
|---|---:|---:|---:|---:|---:|---:|
| ramp | 0.00 | -6.17 | -0.57 | 0.18 | 0.00 | -22.05 |
| smoke | 19.48 | 8.71 | 7.18 | -3.77 | -3.69 | 17.08 |
| soak-10pct | 0.00 | -4.71 | -0.11 | -0.53 | 0.00 | 5.25 |
| soak-20pct | 0.00 | 14.33 | -2.99 | -0.37 | 0.00 | 20.81 |
| soak | 0.00 | -9.02 | -0.78 | 0.92 | 0.00 | -6.29 |
| stress | -2.45 | -11.55 | 0.98 | 0.52 | 0.00 | -2.89 |

## 3. Ресурсы средств мониторинга ЛР4

| run | контейнеров | CPU sum mean, % ядра | RAM sum mean, MiB |
|---|---:|---:|---:|
| lr6-final-ramp-off-default | 4 | 1.10 | 169.16 |
| lr6-final-ramp-off-extended | 4 | 1.51 | 170.33 |
| lr6-final-ramp-on-default | 4 | 0.69 | 166.52 |
| lr6-final-ramp-on-extended | 4 | 0.84 | 165.19 |
| lr6-final-smoke-off-default | 4 | 0.82 | 174.91 |
| lr6-final-smoke-off-extended | 4 | 1.00 | 176.82 |
| lr6-final-smoke-on-default | 4 | 1.10 | 173.73 |
| lr6-final-smoke-on-extended | 4 | 0.73 | 179.35 |
| lr6-final-soak-10pct-off-default | 4 | 2.72 | 202.14 |
| lr6-final-soak-10pct-off-extended | 4 | 3.30 | 192.54 |
| lr6-final-soak-10pct-on-default | 4 | 0.98 | 217.73 |
| lr6-final-soak-10pct-on-extended | 4 | 0.66 | 193.16 |
| lr6-final-soak-20pct-off-default | 4 | 0.89 | 197.95 |
| lr6-final-soak-20pct-off-extended | 4 | 0.71 | 200.09 |
| lr6-final-soak-20pct-on-default | 4 | 1.00 | 195.95 |
| lr6-final-soak-20pct-on-extended | 4 | 0.91 | 203.04 |
| lr6-final-soak-off-default | 4 | 1.05 | 180.58 |
| lr6-final-soak-off-extended | 4 | 3.26 | 182.23 |
| lr6-final-soak-on-default | 4 | 1.46 | 170.68 |
| lr6-final-soak-on-extended | 4 | 3.09 | 185.84 |
| lr6-final-stress-off-default | 4 | 0.99 | 160.62 |
| lr6-final-stress-off-extended | 4 | 1.15 | 164.08 |
| lr6-final-stress-on-default | 4 | 0.62 | 156.32 |
| lr6-final-stress-on-extended | 4 | 0.68 | 166.81 |

## 4. Счётчики экспортёра из Actuator (непосредственно трассировка)

| run | спанов | CPU экспорта, с | выделено байт | записано байт |
|---|---:|---:|---:|---:|
| lr6-final-ramp-off-default | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-ramp-off-extended | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-ramp-on-default | 138080.0 | 1.2564 | 1194954464.0 | 137081731.0 |
| lr6-final-ramp-on-extended | 129063.0 | 1.1877 | 1119090616.0 | 128133574.0 |
| lr6-final-smoke-off-default | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-smoke-off-extended | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-smoke-on-default | 32078.0 | 0.4625 | 282080536.0 | 31812062.0 |
| lr6-final-smoke-on-extended | 31291.0 | 0.4567 | 275142688.0 | 31027211.0 |
| lr6-final-soak-10pct-off-default | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-soak-10pct-off-extended | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-soak-10pct-on-default | 83833.0 | 1.2694 | 817674512.0 | 93020862.0 |
| lr6-final-soak-10pct-on-extended | 82983.0 | 1.1511 | 806410880.0 | 92199891.0 |
| lr6-final-soak-20pct-off-default | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-soak-20pct-off-extended | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-soak-20pct-on-default | 76901.0 | 1.1612 | 818735968.0 | 93966039.0 |
| lr6-final-soak-20pct-on-extended | 77731.0 | 1.1238 | 829315600.0 | 95334038.0 |
| lr6-final-soak-off-default | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-soak-off-extended | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-soak-on-default | 95124.0 | 1.2568 | 836442248.0 | 94423236.0 |
| lr6-final-soak-on-extended | 94309.0 | 1.2910 | 829685304.0 | 93611119.0 |
| lr6-final-stress-off-default | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-stress-off-extended | 0.0 | 0.0000 | 0.0 | 0.0 |
| lr6-final-stress-on-default | 73986.0 | 0.9987 | 650906096.0 | 73438188.0 |
| lr6-final-stress-on-extended | 70912.0 | 0.9252 | 623845736.0 | 70388988.0 |

## 5. Микро-замер операций трассировки

- CPU на спан (ON): 13143 нс; OFF (noop): 677 нс
- Выделено байт на спан (ON): 624; OFF: 32
- Экспортёром: CPU 39698660 нс, выделено 7650720 байт, записано 825805 байт, спанов 2200
- Источник: `docs/lr6-results/tracing-overhead.json`
