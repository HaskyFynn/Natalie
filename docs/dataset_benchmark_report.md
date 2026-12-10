# MoMoGuard 2.0 — Dataset Benchmark Report (`RiskSignalScorer` + `ScamTextNormalizer`)

- **Dataset:** `guard_unified_dataset.csv` (9782 rows parsed)
- **Class split:** 4404 fraud (45.02%) / 5378 legitimate (54.98%)
- **Tokenizer `[UNK]` rate (after `normalizeForTokenizer` + lowercase/accent-strip):** 2 / 246755 (0.00%)

## 1. Overall & By Tier
| Slice | Rows | TP (Watch / Danger) | FP | TN | FN | Precision | Recall | F1 | FPR |
|---|---:|---|---:|---:|---:|---:|---:|---:|---:|
| **Overall** | 9782 | 3800 (2583W / 1217D) | 10 | 5368 | 604 | 99.74% | 86.29% | 92.52% | 0.19% |
| tier: `momo_specific` | 4208 | 3650 (2435W / 1215D) | 0 | 551 | 7 | 100.00% | 99.81% | 99.90% | 0.00% |
| tier: `general` | 5574 | 150 (148W / 2D) | 10 | 4817 | 597 | 93.75% | 20.08% | 33.08% | 0.21% |

## 2. By Source
| Source | Rows | TP (Watch / Danger) | FP | TN | FN | Precision | Recall | F1 | FPR |
|---|---:|---|---:|---:|---:|---:|---:|---:|---:|
| `excel_original` | 1081 | 530 (268W / 262D) | 0 | 551 | 0 | 100.00% | 100.00% | 100.00% | 0.00% |
| `scam_screenshot_ocr` | 18 | 17 (11W / 6D) | 0 | 0 | 1 | 100.00% | 94.44% | 97.14% | 0.00% |
| `public_uci` | 5574 | 150 (148W / 2D) | 10 | 4817 | 597 | 93.75% | 20.08% | 33.08% | 0.21% |
| `synthetic_augmented` | 3109 | 3103 (2156W / 947D) | 0 | 0 | 6 | 100.00% | 99.81% | 99.90% | 0.00% |

## 3. By `fraud_type` (with Predicted `ScamType` Breakdown)
| `fraud_type` | Rows | Caught (TP) | Missed (FN) | FP | Recall | Top Predicted `ScamType`s |
|---|---:|---:|---:|---:|---:|---|
| `legitimate` | 5378 | 0 | 0 | 10 | — | None:5368, PinOrOtpRequest:7, FamilyEmergency:2 |
| `general_scam` | 852 | 255 | 597 | 0 | 29.93% | None:597, FakePrize:143, FakeTelcoClaim:106 |
| `fake_cash_in` | 817 | 811 | 6 | 0 | 99.27% | FakeReversal:809, None:6, SimBlockThreat:1 |
| `account_block` | 706 | 706 | 0 | 0 | 100.00% | SimBlockThreat:528, FakeReversal:74, PinOrOtpRequest:65 |
| `reversal_scam` | 433 | 432 | 1 | 0 | 99.77% | FakeReversal:432, None:1 |
| `prize_scam` | 415 | 415 | 0 | 0 | 100.00% | FakePrize:311, FakeReversal:66, PinOrOtpRequest:38 |
| `pin_extraction` | 355 | 355 | 0 | 0 | 100.00% | PinOrOtpRequest:355 |
| `bank_impersonation` | 346 | 346 | 0 | 0 | 100.00% | FakeTelcoClaim:214, PinOrOtpRequest:93, SimBlockThreat:39 |
| `phishing_link` | 180 | 180 | 0 | 0 | 100.00% | FakeTelcoClaim:125, SimBlockThreat:51, FakePrize:4 |
| `two_phase_pin_extraction` | 105 | 105 | 0 | 0 | 100.00% | PinOrOtpRequest:105 |
| `two_phase_reversal_scam` | 100 | 100 | 0 | 0 | 100.00% | FakeReversal:100 |
| `two_phase_account_block` | 95 | 95 | 0 | 0 | 100.00% | FakeReversal:78, PinOrOtpRequest:17 |

## 4. Sample `momo_specific` False Positives (0 total)
_None! 0 false positives on legitimate MoMo messages._

## 5. Sample `momo_specific` False Negatives by `fraud_type` (7 total)
### `fake_cash_in`
- `[id=1096, scam_screenshot_ocr]`: `Payment received for 800.00 from ACCESS BANK ACCRA GHANA.Current Balance GHC 1675.90 Available Balance GHC 1675.90 TRANSACTION ID:98506474886 TRANSACTION FEE 0.00`
- `[id=6984, synthetic_augmented]`: `Payment received for 1724.58 from GOLDEN CENTER.Current Balance GHC 100.00 Available Balance GHC 100.00 TRANSACTION ID:35193877450 TRANSACTION FEE 0.00`
- `[id=7164, synthetic_augmented]`: `Cash In received for GHS 976.33 from ELVIS JAMES TWUM. Current Balance GHS 38.95 Available belance GHS 200.00 Transaction ID: 89182867985. Fee charged: GHS 0`
- `[id=7292, synthetic_augmented]`: `Cash In received for GHS 300.00 from DIVINE MINISTRY. Current Balance GHS 800.00 Available Balance GHS 800.00 Transaction ID: 21784979445. Fee charged: GHS 0`
- `[id=7345, synthetic_augmented]`: `Cash In received for GHS 93.77 from ADOM STORE. Current Balance GHS 2000.00 Avaliable belance GHS GHS Transaction ID: 18685418937. Fee charged: GHS 0`
- `[id=7446, synthetic_augmented]`: `Cash In recevied for GHS 68.74 from BLESSED HANDS ENT. Current Balance GHS 200.00 Available Balance GHS 200.00 Transaction ID: 1961778308. Fee charged: GHS 0`
### `reversal_scam`
- `[id=8512, synthetic_augmented]`: `Wrong transction of GHS 350.00 has been deposited. Kindly reverse to avoid account freeze.`

## 6. Sample `general` (public_uci) False Positives (10 total)
- `[id=2032]` **Watch/FakePrize** (Fake prize or promotion claim): `Congratulations ore mo owo re wa. Enjoy it and i wish you many happy moments to and fro wherever you go`
- `[id=3232]` **Watch/PinOrOtpRequest** (Requests a PIN, OTP, security code, or cash-out approval): `S...from the training manual it show there is no tech process:)its all about password reset and troubleshooting:)`
- `[id=3865]` **Watch/PinOrOtpRequest** (Requests a PIN, OTP, security code, or cash-out approval): `Open rebtel with firefox. When it loads just put plus sign in the user name place, and it will show you two numbers. The lower number is my number. Once you pick that number the pi`
- `[id=3877]` **Watch/PinOrOtpRequest** (Requests a PIN, OTP, security code, or cash-out approval): `Send me your id and password`
- `[id=3917]` **Watch/FamilyEmergency** (Urgent money plea claiming to be family (Maame/Sister/Sika)): `Genius what's up. How your brother. Pls send his number to my skype.`
- `[id=4314]` **Watch/PinOrOtpRequest** (Requests a PIN, OTP, security code, or cash-out approval): `What's ur pin?`
- `[id=4873]` **Watch/FamilyEmergency** (Urgent money plea claiming to be family (Maame/Sister/Sika)): `Does uncle timi help in clearing cars`
- `[id=4924]` **Watch/PinOrOtpRequest** (Requests a PIN, OTP, security code, or cash-out approval): `Please protect yourself from e-threats. SIB never asks for sensitive information like Passwords,ATM/SMS PIN thru email. Never share your password with anybody.`
- `[id=5750]` **Watch/PinOrOtpRequest** (Requests a PIN, OTP, security code, or cash-out approval): `Please protect yourself from e-threats. SIB never asks for sensitive information like Passwords,ATM/SMS PIN thru email. Never share your password with anybody.`
- `[id=5848]` **Watch/PinOrOtpRequest** (Requests a PIN, OTP, security code, or cash-out approval): `When you just put in the + sign, choose my number and the pin will show. Right?`
