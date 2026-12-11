# All benchmarks

The baseline is PR 24, the candidate has the direct binary codecs. Each number is the mean of two runs.
[README.md](README.md) says how they were made, and how far to trust them.

| Benchmark | Parameters | Baseline B/op | Candidate B/op | Allocation | Baseline ns/op | Candidate ns/op | Time |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| BinaryStreamBenchmarks.readBatch | — | 515,534 | 166,377 | -68% | 86,772 | 46,766 | -46% |
| BinaryStreamBenchmarks.readSingle | — | 32,892 | 7,488 | -77% | 4,194 | 2,128 | -49% |
| BinaryStreamBenchmarks.writeBatch | — | 214,785 | 10,752 | -95% | 63,947 | 30,150 | -53% |
| BinaryStreamBenchmarks.writeSingle | — | 36,664 | 7,336 | -80% | 5,549 | 1,429 | -74% |
| CodecPreparationBenchmarks.preparedDecodeReference | — | 944 | 312 | -67% | 166.9 | 81.4 | -51% |
| CodecPreparationBenchmarks.preparedEncodeReference | — | 1,152 | 736 | -36% | 144.7 | 133.1 | -8% |
| CodecPreparationBenchmarks.wrapperDecode | — | 944 | 312 | -67% | 163.3 | 84.4 | -48% |
| CodecPreparationBenchmarks.wrapperEncode | — | 1,152 | 736 | -36% | 147.0 | 138.5 | -6% |
| CollectionCodecBenchmarks.arrayEncode | size=0 | 24 | 24 | +0% | 4.0 | 4.1 | +1% |
| CollectionCodecBenchmarks.arrayEncode | size=1 | 96 | 80 | -17% | 8.0 | 7.2 | -10% |
| CollectionCodecBenchmarks.arrayEncode | size=1024 | 36,920 | 20,536 | -44% | 2,378 | 1,478 | -38% |
| CollectionCodecBenchmarks.arrayEncode | size=128 | 4,664 | 2,616 | -44% | 322.4 | 186.0 | -42% |
| CollectionCodecBenchmarks.arrayEncode | size=8 | 344 | 216 | -37% | 23.9 | 15.4 | -35% |
| CollectionCodecBenchmarks.arrayToVector | size=0 | 32 | 0 | -100% | 3.6 | 0.7 | -81% |
| CollectionCodecBenchmarks.arrayToVector | size=1 | 96 | 72 | -25% | 9.5 | 7.9 | -18% |
| CollectionCodecBenchmarks.arrayToVector | size=1024 | 45,968 | 21,376 | -53% | 6,977 | 1,909 | -73% |
| CollectionCodecBenchmarks.arrayToVector | size=128 | 5,984 | 2,880 | -52% | 778.6 | 348.5 | -55% |
| CollectionCodecBenchmarks.arrayToVector | size=8 | 368 | 208 | -43% | 24.7 | 17.6 | -29% |
| CollectionCodecBenchmarks.javaCollectionToArray | size=0 | 120 | 16 | -87% | 5.4 | 2.5 | -54% |
| CollectionCodecBenchmarks.javaCollectionToArray | size=1 | 144 | 24 | -83% | 11.0 | 3.7 | -66% |
| CollectionCodecBenchmarks.javaCollectionToArray | size=1024 | 28,832 | 4,112 | -86% | 4,811 | 549.4 | -89% |
| CollectionCodecBenchmarks.javaCollectionToArray | size=128 | 3,624 | 528 | -85% | 602.1 | 73.7 | -88% |
| CollectionCodecBenchmarks.javaCollectionToArray | size=8 | 280 | 48 | -83% | 38.1 | 7.6 | -80% |
| CollectionCodecBenchmarks.javaCollectionToList | size=0 | 0 | 0 |  | 1.0 | 1.0 | -5% |
| CollectionCodecBenchmarks.javaCollectionToList | size=1 | 184 | 24 | -87% | 11.0 | 4.5 | -59% |
| CollectionCodecBenchmarks.javaCollectionToList | size=1024 | 49,368 | 24,576 | -50% | 6,643 | 3,700 | -44% |
| CollectionCodecBenchmarks.javaCollectionToList | size=128 | 6,208 | 3,072 | -51% | 643.3 | 431.9 | -33% |
| CollectionCodecBenchmarks.javaCollectionToList | size=8 | 464 | 192 | -59% | 42.2 | 31.0 | -27% |
| CollectionCodecBenchmarks.javaCollectionToVector | size=0 | 0 | 0 |  | 1.0 | 1.1 | +3% |
| CollectionCodecBenchmarks.javaCollectionToVector | size=1 | 200 | 40 | -80% | 14.4 | 7.3 | -49% |
| CollectionCodecBenchmarks.javaCollectionToVector | size=1024 | 29,768 | 4,976 | -83% | 6,082 | 3,062 | -50% |
| CollectionCodecBenchmarks.javaCollectionToVector | size=128 | 4,000 | 832 | -79% | 724.0 | 377.9 | -48% |
| CollectionCodecBenchmarks.javaCollectionToVector | size=8 | 336 | 64 | -81% | 37.8 | 16.6 | -56% |
| CollectionCodecBenchmarks.listEncode | size=0 | 24 | 24 | -0% | 4.1 | 4.1 | -1% |
| CollectionCodecBenchmarks.listEncode | size=1 | 64 | 48 | -25% | 5.0 | 2.6 | -48% |
| CollectionCodecBenchmarks.listEncode | size=1024 | 40,984 | 8,224 | -80% | 4,071 | 2,123 | -48% |
| CollectionCodecBenchmarks.listEncode | size=128 | 5,144 | 984 | -81% | 477.3 | 264.4 | -45% |
| CollectionCodecBenchmarks.listEncode | size=8 | 344 | 88 | -74% | 30.1 | 17.3 | -42% |
| CollectionCodecBenchmarks.scalaListToArray | size=0 | 16 | 16 | -0% | 2.7 | 2.6 | -7% |
| CollectionCodecBenchmarks.scalaListToArray | size=1 | 144 | 24 | -83% | 11.6 | 5.0 | -57% |
| CollectionCodecBenchmarks.scalaListToArray | size=1024 | 49,240 | 4,112 | -92% | 5,886 | 3,616 | -39% |
| CollectionCodecBenchmarks.scalaListToArray | size=128 | 6,156 | 528 | -91% | 649.0 | 424.8 | -35% |
| CollectionCodecBenchmarks.scalaListToArray | size=8 | 448 | 48 | -89% | 40.3 | 13.4 | -67% |
| CollectionCodecBenchmarks.scalaListToVector | size=0 | 0 | 0 |  | 1.2 | 0.9 | -30% |
| CollectionCodecBenchmarks.scalaListToVector | size=1 | 296 | 40 | -86% | 16.8 | 6.9 | -59% |
| CollectionCodecBenchmarks.scalaListToVector | size=1024 | 45,952 | 4,976 | -89% | 5,463 | 5,175 | -5% |
| CollectionCodecBenchmarks.scalaListToVector | size=128 | 5,968 | 832 | -86% | 672.5 | 544.6 | -19% |
| CollectionCodecBenchmarks.scalaListToVector | size=8 | 600 | 64 | -89% | 48.4 | 17.7 | -64% |
| CollectionCodecBenchmarks.scalaVectorToVector | size=0 | 0 | 0 |  | 1.4 | 0.9 | -31% |
| CollectionCodecBenchmarks.scalaVectorToVector | size=1 | 56 | 16 | -71% | 6.5 | 2.7 | -58% |
| CollectionCodecBenchmarks.scalaVectorToVector | size=1024 | 21,160 | 32 | -100% | 2,476 | 410.2 | -83% |
| CollectionCodecBenchmarks.scalaVectorToVector | size=128 | 2,680 | 32 | -99% | 255.1 | 52.5 | -79% |
| CollectionCodecBenchmarks.scalaVectorToVector | size=8 | 192 | 16 | -92% | 18.4 | 4.9 | -73% |
| CollectionCodecBenchmarks.vectorEncode | size=0 | 24 | 24 | +0% | 4.0 | 4.1 | +2% |
| CollectionCodecBenchmarks.vectorEncode | size=1 | 88 | 48 | -45% | 6.4 | 2.7 | -58% |
| CollectionCodecBenchmarks.vectorEncode | size=1024 | 45,840 | 4,256 | -91% | 4,202 | 1,339 | -68% |
| CollectionCodecBenchmarks.vectorEncode | size=128 | 5,856 | 568 | -90% | 488.1 | 132.5 | -73% |
| CollectionCodecBenchmarks.vectorEncode | size=8 | 392 | 88 | -78% | 27.3 | 14.2 | -48% |
| DataStreamBenchmarks.readBatchEmbeddedSchema | — | 632,113 | 271,985 | -57% | 776,131 | 70,448 | see README |
| DataStreamBenchmarks.readBatchGivenSchema | — | 639,743 | 275,657 | -57% | 112,584 | 70,501 | -37% |
| DataStreamBenchmarks.writeBatch | — | 429,308 | 203,625 | -53% | 88,277 | 39,304 | -55% |
| DomainCodecBenchmarks.decodeOrder | — | 2,276 | 896 | -61% | 435.8 | 237.9 | -45% |
| DomainCodecBenchmarks.decodeOrderBinary | — | 7,688 | 6,200 | -19% | 1,175 | 997.2 | -15% |
| DomainCodecBenchmarks.encodeOrder | — | 3,144 | 2,520 | -20% | 449.6 | 378.1 | -16% |
| DomainCodecBenchmarks.encodeOrderBinary | — | 3,584 | 3,024 | -16% | 911.7 | 890.3 | -2% |
| DomainPreparationBenchmarks.deriveSchema | — | 137,202 | 46,812 | -66% | 26,739 | 8,237 | -69% |
| DomainPreparationBenchmarks.prepareDecoder | — | 12,024 | 6,232 | -48% | 1,498 | 1,034 | -31% |
| DomainPreparationBenchmarks.prepareEncoder | — | 24,040 | 4,764 | -80% | 3,200 | 1,132 | -65% |
| KafkaSerdeBenchmarks.deserialize | — | 32,916 | 2,728 | -92% | 4,161 | 830.0 | -80% |
| KafkaSerdeBenchmarks.serialize | — | 25,320 | 1,552 | -94% | 3,633 | 484.8 | -87% |
| MapCodecBenchmarks.mapEncode | size=0 | 48 | 48 | -0% | 1.8 | 1.8 | -0% |
| MapCodecBenchmarks.mapEncode | size=1 | 188 | 160 | -15% | 10.0 | 8.8 | -12% |
| MapCodecBenchmarks.mapEncode | size=1024 | 90,248 | 49,288 | -45% | 14,098 | 12,021 | -15% |
| MapCodecBenchmarks.mapEncode | size=128 | 8,280 | 6,232 | -25% | 1,244 | 987.3 | -21% |
| MapCodecBenchmarks.mapEncode | size=8 | 512 | 384 | -25% | 51.3 | 45.5 | -11% |
| MapCodecBenchmarks.stringKeyMapDecode | size=0 | 0 | 0 |  | 1.1 | 1.2 | +7% |
| MapCodecBenchmarks.stringKeyMapDecode | size=1 | 40 | 24 | -40% | 8.8 | 7.9 | -10% |
| MapCodecBenchmarks.stringKeyMapDecode | size=1024 | 217,585 | 188,745 | -13% | 38,795 | 38,914 | +0% |
| MapCodecBenchmarks.stringKeyMapDecode | size=128 | 20,872 | 18,680 | -11% | 4,050 | 3,990 | -1% |
| MapCodecBenchmarks.stringKeyMapDecode | size=8 | 1,112 | 840 | -24% | 262.1 | 187.1 | -29% |
| MapCodecBenchmarks.utf8KeyMapDecode | size=0 | 0 | 0 |  | 1.1 | 1.2 | +7% |
| MapCodecBenchmarks.utf8KeyMapDecode | size=1 | 40 | 24 | -40% | 9.5 | 8.6 | -9% |
| MapCodecBenchmarks.utf8KeyMapDecode | size=1024 | 205,817 | 189,265 | -8% | 41,083 | 41,980 | +2% |
| MapCodecBenchmarks.utf8KeyMapDecode | size=128 | 22,928 | 20,736 | -10% | 4,100 | 3,930 | -4% |
| MapCodecBenchmarks.utf8KeyMapDecode | size=8 | 1,112 | 840 | -24% | 282.6 | 206.3 | -27% |
| MessageFileBenchmarks.write | size=1300 | 1,896 | 0 | -100% | 1,142 | 1,027 | -10% |
| MessageFileBenchmarks.write | size=520 | 1,016 | 0 | -100% | 514.5 | 494.1 | -4% |
| MessageFileBenchmarks.write | size=800 | 1,496 | 0 | -100% | 717.6 | 837.9 | +17% |
| MessageMapBenchmarks.write | entries=4 | 444 | 0 | -100% | 108.3 | 98.6 | -9% |
| MessageMapBenchmarks.write | entries=8 | 600 | 0 | -100% | 193.9 | 177.5 | -8% |
| MessageMapBenchmarks.write | entries=9 | 756 | 432 | -43% | 228.2 | 177.1 | -22% |
| MessageSerdeBenchmarks.deserialize | shape=bytes-64k | 75,104 | 65,744 | -12% | 2,414 | 1,711 | -29% |
| MessageSerdeBenchmarks.deserialize | shape=text-1k | 11,632 | 2,296 | -80% | 494.5 | 94.3 | -81% |
| MessageSerdeBenchmarks.deserialize | shape=tiny | 9,840 | 344 | -97% | 472.2 | 40.0 | -92% |
| MessageSerdeBenchmarks.serialize | shape=bytes-64k | 199,576 | 65,704 | -67% | 5,649 | 1,600 | -72% |
| MessageSerdeBenchmarks.serialize | shape=text-1k | 5,896 | 2,232 | -62% | 225.0 | 82.2 | -63% |
| MessageSerdeBenchmarks.serialize | shape=tiny | 2,912 | 264 | -91% | 245.3 | 25.8 | -89% |
| MessageStreamBenchmarks.readTiny | — | 9,864 | 672 | -93% | 481.0 | 123.1 | -74% |
| MessageStreamBenchmarks.writeTiny | — | 2,944 | 2,732 | -7% | 241.0 | 218.4 | -9% |
| MessageStringBenchmarks.write | length=1024 | 1,136 | 1,040 | -8% | 59.2 | 58.3 | -2% |
| MessageStringBenchmarks.write | length=128 | 240 | 144 | -40% | 32.8 | 22.6 | -31% |
| MessageStringBenchmarks.write | length=20000 | 20,112 | 20,016 | -0% | 830.1 | 815.0 | -2% |
| MessageStringBenchmarks.write | length=32 | 144 | 48 | -67% | 27.3 | 15.9 | -42% |
| MessageStringBenchmarks.write | length=8 | 120 | 0 | -100% | 26.0 | 16.2 | -38% |
| OptionBenchmarks.decodeOptions | presence=none | 112 | 40 | -64% | 17.7 | 8.8 | -50% |
| OptionBenchmarks.decodeOptions | presence=some | 336 | 224 | -33% | 60.1 | 38.9 | -35% |
| OptionBenchmarks.encodeOptions | presence=none | 80 | 80 | -0% | 16.4 | 15.1 | -8% |
| OptionBenchmarks.encodeOptions | presence=some | 312 | 288 | -8% | 80.6 | 84.2 | +4% |
| OrderFieldEncodeBenchmarks.fieldAttributes | — | 392 | 392 | +0% | 30.2 | 30.3 | +0% |
| OrderFieldEncodeBenchmarks.fieldBilling | — | 248 | 248 | +0% | 29.5 | 30.0 | +2% |
| OrderFieldEncodeBenchmarks.fieldCreated | — | 24 | 24 | +0% | 1.8 | 1.8 | +2% |
| OrderFieldEncodeBenchmarks.fieldCustomer | — | 64 | 64 | +0% | 5.5 | 5.5 | +1% |
| OrderFieldEncodeBenchmarks.fieldEmail | — | 64 | 64 | -0% | 6.1 | 6.0 | -1% |
| OrderFieldEncodeBenchmarks.fieldId | — | 168 | 88 | -48% | 18.3 | 12.1 | -34% |
| OrderFieldEncodeBenchmarks.fieldItems | — | 936 | 864 | -8% | 110.9 | 109.8 | -1% |
| OrderFieldEncodeBenchmarks.fieldLoyaltyPoints | — | 48 | 24 | -50% | 2.1 | 1.3 | -37% |
| OrderFieldEncodeBenchmarks.fieldNotes | — | 0 | 0 |  | 0.7 | 0.7 |  |
| OrderFieldEncodeBenchmarks.fieldPayment | — | 180 | 152 | -16% | 19.0 | 16.0 | -16% |
| OrderFieldEncodeBenchmarks.fieldScores | — | 392 | 88 | -78% | 27.4 | 14.7 | -46% |
| OrderFieldEncodeBenchmarks.fieldShipping | — | 320 | 320 | +0% | 30.8 | 31.6 | +2% |
| OrderFieldEncodeBenchmarks.fieldStatus | — | 0 | 0 |  | 1.6 | 1.5 | -8% |
| OrderFieldEncodeBenchmarks.fieldTotal | — | 104 | 80 | -23% | 6.9 | 5.8 | -17% |
| RecordBinaryBenchmarks.decodeBinary | — | 1,720 | 1,088 | -37% | 272.2 | 221.2 | -19% |
| RecordBinaryBenchmarks.encodeBinary | — | 1,224 | 808 | -34% | 312.0 | 289.4 | -7% |
| RecordCodecBenchmarks.decodeFlat | — | 168 | 40 | -76% | 23.8 | 7.9 | -67% |
| RecordCodecBenchmarks.decodeFlatDirectReference | — | 104 | 40 | -62% | 11.8 | 6.3 | -47% |
| RecordCodecBenchmarks.decodeNested | — | 944 | 312 | -67% | 142.5 | 81.3 | -43% |
| RecordCodecBenchmarks.decodeWide | — | 528 | 112 | -79% | 42.0 | 19.4 | -54% |
| RecordCodecBenchmarks.encodeFlat | — | 200 | 136 | -32% | 21.3 | 19.3 | -9% |
| RecordCodecBenchmarks.encodeFlatDirectReference | — | 176 | 136 | -23% | 12.2 | 9.8 | -19% |
| RecordCodecBenchmarks.encodeNested | — | 1,152 | 736 | -36% | 145.3 | 135.7 | -7% |
| RecordCodecBenchmarks.encodeWide | — | 680 | 392 | -42% | 52.2 | 37.3 | -29% |
| RecordPreparationBenchmarks.prepareFlatEncoder | — | 1,216 | 152 | -87% | 162.6 | 31.1 | -81% |
| RecordPreparationBenchmarks.prepareNestedEncoder | — | 11,208 | 808 | -93% | 1,533 | 287.8 | -81% |
| RecordPreparationBenchmarks.prepareWideEncoder | — | 7,968 | 376 | -95% | 1,064 | 157.8 | -85% |
| ScalarCodecBenchmarks.decimalDecode | — | 208 | 64 | -69% | 13.4 | 4.2 | -69% |
| ScalarCodecBenchmarks.decimalEncode | — | 104 | 80 | -23% | 7.1 | 5.7 | -19% |
| ScalarCodecBenchmarks.eitherLeftDecode | — | 16 | 16 | +0% | 1.9 | 1.9 | -0% |
| ScalarCodecBenchmarks.eitherLeftEncode | — | 80 | 80 | +0% | 6.2 | 6.3 | +1% |
| ScalarCodecBenchmarks.eitherRightDecode | — | 32 | 16 | -50% | 4.2 | 2.2 | -47% |
| ScalarCodecBenchmarks.eitherRightEncode | — | 16 | 0 | -100% | 1.6 | 1.2 | -27% |
| ScalarCodecBenchmarks.enumDecode | — | 64 | 0 | -100% | 19.2 | 2.5 | -87% |
| ScalarCodecBenchmarks.enumEncode | — | 0 | 0 |  | 8.6 | 8.0 | -7% |
| ScalarCodecBenchmarks.instantDecode | — | 24 | 24 | +0% | 2.2 | 2.2 | +0% |
| ScalarCodecBenchmarks.instantEncode | — | 24 | 24 | +0% | 1.9 | 1.9 | +1% |
| ScalarCodecBenchmarks.localDateTimeDecode | — | 72 | 72 | +0% | 10.8 | 10.9 | +1% |
| ScalarCodecBenchmarks.localDateTimeEncode | — | 24 | 24 | -0% | 3.7 | 3.7 | -0% |
| ScalarCodecBenchmarks.optionIntDecode | — | 32 | 16 | -50% | 2.5 | 1.7 | -31% |
| ScalarCodecBenchmarks.optionIntEncode | — | 16 | 0 | -100% | 1.7 | 1.0 | -38% |
| ScalarCodecBenchmarks.optionStringDecode | — | 16 | 16 | +0% | 1.6 | 1.6 | +1% |
| ScalarCodecBenchmarks.optionStringEncode | — | 80 | 80 | -0% | 6.3 | 6.3 | -0% |
| ScalarCodecBenchmarks.stringEncode | — | 80 | 80 | +0% | 5.7 | 5.8 | +1% |
| ScalarCodecBenchmarks.unionDecode | — | 88 | 40 | -55% | 12.9 | 9.8 | -24% |
| ScalarCodecBenchmarks.unionEncode | — | 192 | 192 | -0% | 20.0 | 18.2 | -9% |
| ScalarCodecBenchmarks.uuidDecode | — | 32 | 32 | -0% | 18.4 | 14.1 | -23% |
| ScalarCodecBenchmarks.uuidEncode | — | 168 | 88 | -48% | 18.8 | 11.9 | -37% |
| ScalarTypeCodecBenchmarks.byteArrayDecode | — | 0 | 0 |  | 0.8 | 0.8 |  |
| ScalarTypeCodecBenchmarks.byteArrayEncode | — | 56 | 56 | +0% | 3.4 | 3.5 | +2% |
| ScalarTypeCodecBenchmarks.byteBufferDecode | — | 0 | 0 |  | 0.6 | 0.7 |  |
| ScalarTypeCodecBenchmarks.byteBufferEncode | — | 0 | 0 |  | 0.5 | 0.5 |  |
| ScalarTypeCodecBenchmarks.byteListDecode | — | 744 | 752 | +1% | 61.9 | 63.2 | +2% |
| ScalarTypeCodecBenchmarks.byteListEncode | — | 184 | 104 | -43% | 81.0 | 68.3 | -16% |
| ScalarTypeCodecBenchmarks.decimalFixedDecode | — | 128 | 64 | -50% | 8.7 | 3.6 | -59% |
| ScalarTypeCodecBenchmarks.decimalFixedEncode | — | 96 | 48 | -50% | 10.2 | 5.8 | -43% |
| ScalarTypeCodecBenchmarks.decimalStringDecode | — | 96 | 96 | +0% | 10.0 | 10.1 | +0% |
| ScalarTypeCodecBenchmarks.decimalStringEncode | — | 56 | 56 | -0% | 6.4 | 6.2 | -3% |
| ScalarTypeCodecBenchmarks.fixedBytesDecode | — | 0 | 0 |  | 0.8 | 0.8 |  |
| ScalarTypeCodecBenchmarks.fixedBytesEncode | — | 136 | 80 | -41% | 6.6 | 3.7 | -43% |
| ScalarTypeCodecBenchmarks.fixedStringDecode | — | 80 | 80 | +0% | 8.1 | 8.3 | +2% |
| ScalarTypeCodecBenchmarks.fixedStringEncode | — | 184 | 128 | -30% | 10.1 | 7.2 | -28% |
| ScalarTypeCodecBenchmarks.localDateDecode | — | 40 | 24 | -40% | 5.4 | 4.4 | -20% |
| ScalarTypeCodecBenchmarks.localDateEncode | — | 32 | 16 | -50% | 4.4 | 3.0 | -32% |
| ScalarTypeCodecBenchmarks.localTimeDecode | — | 24 | 24 | -0% | 2.8 | 2.8 | -0% |
| ScalarTypeCodecBenchmarks.localTimeEncode | — | 24 | 24 | +0% | 1.5 | 1.5 | +1% |
| ScalarTypeCodecBenchmarks.offsetDateTimeDecode | — | 1,624 | 96 | -94% | 431.1 | 66.0 | -85% |
| ScalarTypeCodecBenchmarks.offsetDateTimeDecodeFromReader | — | 1,736 | 96 | -94% | 457.9 | 33.2 | -93% |
| ScalarTypeCodecBenchmarks.offsetDateTimeEncode | — | 288 | 136 | -53% | 119.7 | 17.9 | -85% |
| ScalarTypeCodecBenchmarks.stringDecode | — | 0 | 0 |  | 0.8 | 0.8 |  |
| ScalarTypeCodecBenchmarks.stringDecodeFromReader | — | 72 | 72 | +0% | 6.3 | 6.7 | +7% |
| ScalarTypeCodecBenchmarks.timestampDecode | — | 32 | 32 | +0% | 2.9 | 2.9 | +1% |
| ScalarTypeCodecBenchmarks.timestampEncode | — | 24 | 24 | +0% | 3.5 | 3.5 | +1% |
| ScalarTypeCodecBenchmarks.uuidDecodeFromReader | — | 144 | 64 | -56% | 27.2 | 26.6 | -2% |
| SchemaDerivationBenchmarks.deriveExported | — | 88,652 | 21,648 | -76% | 11,969 | 3,905 | -67% |
| SchemaDerivationBenchmarks.deriveRaw | — | 86,888 | 20,552 | -76% | 10,650 | 3,005 | -72% |
| SchemaEvolutionBenchmarks.decodeAlternatingWriters | — | 260 | 104 | -60% | 42.6 | 26.2 | -39% |
| SchemaEvolutionBenchmarks.decodeMatchingWriter | — | 340 | 112 | -67% | 45.6 | 20.4 | -55% |
| SchemaEvolutionBenchmarks.decodeOlderWriter | — | 200 | 96 | -52% | 33.4 | 26.5 | -21% |
| SchemaEvolutionBenchmarks.decodeReorderedWriter | — | 360 | 112 | -69% | 58.9 | 35.6 | -40% |
| SchemaEvolutionBenchmarks.decodeResolvedBinary | — | 648 | 544 | -16% | 96.4 | 78.0 | -19% |
| SchemaValidationBenchmarks.validateOrder | — | 1,520 | 1,520 | -0% | 608.0 | 596.5 | -2% |
| SealedTraitBenchmarks.decodeSealed | branch=first | 240 | 56 | -77% | 44.3 | 16.1 | -64% |
| SealedTraitBenchmarks.decodeSealed | branch=last | 240 | 56 | -77% | 52.4 | 18.7 | -64% |
| SealedTraitBenchmarks.encodeSealed | branch=first | 184 | 160 | -13% | 33.1 | 31.4 | -5% |
| SealedTraitBenchmarks.encodeSealed | branch=last | 184 | 160 | -13% | 34.4 | 30.0 | -13% |
| StreamSetupBenchmarks.arrayDecoder | — | 144 | 144 | +0% | 6.8 | 6.9 | +2% |
| StreamSetupBenchmarks.bufferedEncoder | — | 2,840 | 2,840 | -0% | 193.4 | 193.1 | -0% |
| StreamSetupBenchmarks.copyMessage | — | 336 | 336 | +0% | 7.8 | 8.0 | +2% |
| StreamSetupBenchmarks.dataReaderSetup | — | 85,268 | 85,064 | -0% | 20,343 | 17,315 | -15% |
| StreamSetupBenchmarks.dataWriterSetup | — | 165,168 | 166,520 | +1% | 4,959 | 4,862 | -2% |
| StreamSetupBenchmarks.datumReader | — | 208 | 208 | +0% | 10.0 | 10.2 | +2% |
| StreamSetupBenchmarks.datumWriter | — | 24 | 24 | +0% | 1.4 | 1.4 | +1% |
| StreamSetupBenchmarks.encodeAndWrite | — | 6,424 | 5,856 | -9% | 1,056 | 999.4 | -5% |
| StreamSetupBenchmarks.encodeOnly | — | 3,144 | 2,520 | -20% | 444.2 | 384.1 | -14% |
| StreamSetupBenchmarks.prepareDecoder | — | 11,816 | 6,232 | -47% | 1,477 | 974.7 | -34% |
| StreamSetupBenchmarks.prepareEncoder | — | 18,664 | 4,712 | -75% | 2,377 | 1,084 | -54% |
| StreamSetupBenchmarks.readAndDecode | — | 12,224 | 10,808 | -12% | 2,200 | 1,926 | -12% |
| StreamSetupBenchmarks.streamDecoder | — | 8,376 | 8,376 | +0% | 229.6 | 237.2 | +3% |
| StreamSetupBenchmarks.writeOnly | — | 3,320 | 3,272 | -1% | 587.1 | 666.4 | +14% |
| UnionCodecBenchmarks.optionRecordNoneDecode | — | 0 | 0 |  | 0.5 | 0.5 |  |
| UnionCodecBenchmarks.optionRecordNoneEncode | — | 0 | 0 |  | 0.7 | 0.6 |  |
| UnionCodecBenchmarks.optionRecordSomeDecode | — | 128 | 76 | -41% | 26.8 | 13.7 | -49% |
| UnionCodecBenchmarks.optionRecordSomeEncode | — | 312 | 312 | -0% | 50.4 | 40.2 | -20% |
| UnionCodecBenchmarks.scala3EnumDecode | — | 64 | 16 | -75% | 24.1 | 13.2 | -45% |
| UnionCodecBenchmarks.scala3EnumEncode | — | 0 | 0 |  | 26.0 | 18.7 | -28% |
| UnionCodecBenchmarks.wideEnumDecode | — | 64 | 0 | -100% | 21.6 | 4.5 | -79% |
| UnionCodecBenchmarks.wideEnumDecodeOtherSchema | — | 64 | 0 | -100% | 20.9 | 4.3 | -80% |
| UnionCodecBenchmarks.wideEnumEncode | — | 0 | 0 |  | 12.7 | 11.4 | -10% |
| UnionCodecBenchmarks.wideUnionDecode | — | 72 | 24 | -67% | 18.3 | 9.0 | -51% |
| UnionCodecBenchmarks.wideUnionEncode | — | 120 | 120 | -0% | 41.0 | 32.3 | -21% |
| WideAndEvolvedCodecBenchmarks.decodeOlderWriterSchema | — | 96 | 24 | -75% | 15.6 | 10.4 | -33% |
| WideAndEvolvedCodecBenchmarks.decodeWide30 | — | 944 | 224 | -76% | 211.9 | 94.3 | -55% |
| WideAndEvolvedCodecBenchmarks.encodeWide30 | — | 1,352 | 896 | -34% | 192.8 | 176.8 | -8% |
| WideRecordBenchmarks.decodeWide30 | — | 840 | 192 | -77% | 159.5 | 99.8 | -37% |
| WideRecordBenchmarks.encodeWide30 | — | 1,280 | 896 | -30% | 191.0 | 185.0 | -3% |

Only in the candidate, because they measure the direct path by itself: `DirectDecodeBenchmarks.decodeOrderDirect`, `DirectDecodeBenchmarks.prepareOrderDecode`, `DirectDecodeBenchmarks.prepareOrderDirect`, `DomainCodecBenchmarks.encodeOrderBinaryDirect`, `DomainPreparationBenchmarks.prepareDirectWriter`, `RecordBinaryBenchmarks.encodeBinaryDirect`, `RecordBinaryDirectBenchmarks.decodeBinaryDirect`, `WideDirectDecodeBenchmarks.decodeWide30Binary`, `WideDirectDecodeBenchmarks.decodeWide30Direct`.
