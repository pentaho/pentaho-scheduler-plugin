/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/



package org.pentaho.platform.api.scheduler2;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class JobParamsAdapterTest {
  @Test
  public void testMarshal() throws Exception {
    JobParamsAdapter adapter = new JobParamsAdapter();

    Map<String, Object> dataMap = new HashMap<>();
    dataMap.put( "a", "A" );
    dataMap.put( "bb", "[B]" );
    dataMap.put( "ccc", "[C].[CCC]" );
    dataMap.put( "dddd", "[D].[DDD,ddd]" );
    dataMap.put( "eeeee", null );
    dataMap.put( null, "FFFFFF" );
    JobParams expectedJobParams = createJobParams( new JobParam[]{
      createJobParam( "a", "A" ),
      createJobParam( "bb", "[B]" ),
      createJobParam( "ccc", "[C].[CCC]" ),
      createJobParam( "dddd", "[D].[DDD,ddd]" )
    } );

    final JobParams resultJobParams = adapter.marshal( dataMap );

    assertNotNull( resultJobParams );
    assertNotNull( resultJobParams.jobParams );
    java.util.Arrays.sort( resultJobParams.jobParams, new JobParamWholeComparator() );
    assertJobParamArrayEquals( "", expectedJobParams.jobParams, resultJobParams.jobParams );
  }

  @Test
  public void testMarshal_PreservesEmptyRootVariableAndTrackingKey() throws Exception {
    Map<String, Object> dataMap = new HashMap<>();
    dataMap.put( "VariableTest", "" );
    dataMap.put( "kettleVariablesOverrideTracked", "true" );
    dataMap.put( "variables", new HashMap<String, String>() {{
      put( "VariableTest", "" );
    }} );

    JobParams result = new JobParamsAdapter().marshal( dataMap );
    Arrays.sort( result.jobParams, new JobParamWholeComparator() );

    assertJobParamArrayEquals( "", createJobParams( new JobParam[]{
      createJobParam( "VariableTest", "" ),
      createJobParam( "kettleVariablesOverrideTracked", "true" )
    } ).jobParams, result.jobParams );
  }

  @Test
  public void testMarshal_LegacyPreferenceUsesEmptyVariablesManifestValue() throws Exception {
    String propertyName = "KETTLE_SCHEDULE_PREFER_KETTLE_PROPERTIES";
    String originalValue = System.getProperty( propertyName );
    try {
      System.setProperty( propertyName, "true" );
      Map<String, Object> dataMap = new HashMap<>();
      dataMap.put( "VariableTest", "/data/stored" );
      dataMap.put( "variables", Map.of( "VariableTest", "" ) );

      JobParams result = new JobParamsAdapter().marshal( dataMap );

      assertJobParamArrayEquals( "", createJobParams( new JobParam[]{
        createJobParam( "VariableTest", "" )
      } ).jobParams, result.jobParams );
    } finally {
      restoreSystemProperty( propertyName, originalValue );
    }
  }

  @Test
  public void testMarshal_TrackedScheduleKeepsExplicitVariableValue() throws Exception {
    String propertyName = "KETTLE_SCHEDULE_PREFER_KETTLE_PROPERTIES";
    String originalValue = System.getProperty( propertyName );
    try {
      System.setProperty( propertyName, "true" );
      Map<String, Object> dataMap = new HashMap<>();
      dataMap.put( "VariableTest", "/data/custom" );
      dataMap.put( "kettleVariablesOverrideTracked", "true" );
      dataMap.put( "variables", Map.of( "VariableTest", "" ) );

      JobParams result = new JobParamsAdapter().marshal( dataMap );
      Arrays.sort( result.jobParams, new JobParamWholeComparator() );

      assertJobParamArrayEquals( "", createJobParams( new JobParam[]{
        createJobParam( "VariableTest", "/data/custom" ),
        createJobParam( "kettleVariablesOverrideTracked", "true" )
      } ).jobParams, result.jobParams );
    } finally {
      restoreSystemProperty( propertyName, originalValue );
    }
  }

  @Test
  public void testMarshal_LegacyScheduleKeepsStoredValueByDefault() throws Exception {
    String propertyName = "KETTLE_SCHEDULE_PREFER_KETTLE_PROPERTIES";
    String originalValue = System.getProperty( propertyName );
    try {
      System.clearProperty( propertyName );
      Map<String, Object> dataMap = new HashMap<>();
      dataMap.put( "VariableTest", "/data/stored" );
      dataMap.put( "variables", Map.of( "VariableTest", "" ) );

      JobParams result = new JobParamsAdapter().marshal( dataMap );

      assertJobParamArrayEquals( "", createJobParams( new JobParam[]{
        createJobParam( "VariableTest", "/data/stored" )
      } ).jobParams, result.jobParams );
    } finally {
      restoreSystemProperty( propertyName, originalValue );
    }
  }

  @Test
  public void testMarshal_LegacyPreferenceKeepsNonEmptyManifestValue() throws Exception {
    String propertyName = "KETTLE_SCHEDULE_PREFER_KETTLE_PROPERTIES";
    String originalValue = System.getProperty( propertyName );
    try {
      System.setProperty( propertyName, "true" );
      Map<String, Object> dataMap = new HashMap<>();
      dataMap.put( "projectDir", "/projects/demo" );
      dataMap.put( "variables", Map.of( "projectDir", "/projects/demo" ) );

      JobParams result = new JobParamsAdapter().marshal( dataMap );

      assertJobParamArrayEquals( "", createJobParams( new JobParam[]{
        createJobParam( "projectDir", "/projects/demo" )
      } ).jobParams, result.jobParams );
    } finally {
      restoreSystemProperty( propertyName, originalValue );
    }
  }

  @Test
  public void testMarshal_LegacyPreferenceIgnoresStoredMapInnerVariable() throws Exception {
    String propertyName = "KETTLE_SCHEDULE_PREFER_KETTLE_PROPERTIES";
    String originalValue = System.getProperty( propertyName );
    try {
      System.setProperty( propertyName, "true" );
      Map<String, Object> dataMap = new HashMap<>();
      dataMap.put( "options", Map.of( "VariableTest", "/data/stored" ) );
      dataMap.put( "variables", Map.of( "VariableTest", "" ) );

      JobParams result = new JobParamsAdapter().marshal( dataMap );

      assertJobParamArrayEquals( "", createJobParams( new JobParam[]{
        createJobParam( "VariableTest", "" )
      } ).jobParams, result.jobParams );
    } finally {
      restoreSystemProperty( propertyName, originalValue );
    }
  }

  @Test
  public void testMarshal_LegacyPreferenceKeepsMapInnerValuesWhenContainerNameMatchesVariable() throws Exception {
    String propertyName = "KETTLE_SCHEDULE_PREFER_KETTLE_PROPERTIES";
    String originalValue = System.getProperty( propertyName );
    try {
      System.setProperty( propertyName, "true" );
      Map<String, Object> dataMap = new HashMap<>();
      dataMap.put( "VariableTest", Map.of( "unrelated", "value" ) );
      dataMap.put( "variables", Map.of( "VariableTest", "" ) );

      JobParams result = new JobParamsAdapter().marshal( dataMap );
      Arrays.sort( result.jobParams, new JobParamWholeComparator() );

      assertJobParamArrayEquals( "", createJobParams( new JobParam[]{
        createJobParam( "VariableTest", "" ),
        createJobParam( "unrelated", "value" )
      } ).jobParams, result.jobParams );
    } finally {
      restoreSystemProperty( propertyName, originalValue );
    }
  }

  @Test
  public void testMarshalMultiValue() throws Exception {
    JobParamsAdapter adapter = new JobParamsAdapter();

    Map<String, Object> dataMap = new HashMap<>();
    dataMap.put( "a", "A" );
    dataMap.put( "bb", "[B]" );
    List<String> cValue = Arrays.asList( "[C].[CCC]", "[D].[DDD,ddd]" );
    dataMap.put( "ccc", cValue );
    List<String> eValue = Arrays.asList( null, "FFFFFF" );
    dataMap.put( "eeeee", eValue );
    dataMap.put( "ffffff", new String[] { "val1", "val2", "val3" } );
    JobParams expectedJobParams = createJobParams( new JobParam[]{
      createJobParam( "a", "A" ),
      createJobParam( "bb", "[B]" ),
      createJobParam( "ccc", "[C].[CCC]" ),
      createJobParam( "ccc", "[D].[DDD,ddd]" ),
      createJobParam( "eeeee", "FFFFFF" ),
      createJobParam( "ffffff", "val1" ),
      createJobParam( "ffffff", "val2" ),
      createJobParam( "ffffff", "val3" )
    } );

    final JobParams resultJobParams = adapter.marshal( dataMap );

    assertNotNull( resultJobParams );
    assertNotNull( resultJobParams.jobParams );
    Arrays.sort( resultJobParams.jobParams, new JobParamWholeComparator() );
    assertJobParamArrayEquals( "", expectedJobParams.jobParams, resultJobParams.jobParams );
  }

  @Test
  public void testMarshalRemovesVariableDuplicate() throws Exception {
    JobParamsAdapter adapter = new JobParamsAdapter();

    Map<String, Object> dataMap = new HashMap<>();
    HashMap<String, String> variables = new HashMap<>();
    variables.put( "test1", "val1" );
    variables.put( "test2", "val2" );
    HashMap<String, String> parameters = new HashMap<>();
    parameters.put( "test2", "val2Updated" );

    dataMap.put( "variables", variables );
    dataMap.put( "parameters", parameters );
    dataMap.put( "test3", "val3" );


    JobParams expectedJobParams = createJobParams( new JobParam[]{
      createJobParam( "test1", "val1" ),
      createJobParam( "test2", "val2Updated" ),
      createJobParam( "test3", "val3" )
    } );

    final JobParams resultJobParams = adapter.marshal( dataMap );

    assertNotNull( resultJobParams );
    assertNotNull( resultJobParams.jobParams );

    Arrays.sort( resultJobParams.jobParams, new JobParamWholeComparator() );
    assertJobParamArrayEquals( "", expectedJobParams.jobParams, resultJobParams.jobParams );
  }

  private void assertJobParamArrayEquals( String msg, JobParam[] expected, final JobParam[] actual ) {
    Assert.assertNotNull( msg + " null", actual );
    Assert.assertEquals( msg + " length", expected.length, actual.length );
    for ( int i = 0; i < expected.length; i++ ) {
      assertJobParamEquals( msg + " [" + i + "]", expected[i], actual[i] );
    }
  }

  private void restoreSystemProperty( String name, String value ) {
    if ( value == null ) {
      System.clearProperty( name );
    } else {
      System.setProperty( name, value );
    }
  }

  private void assertJobParamEquals( String msg, final JobParam expected, final JobParam actual ) {
    Assert.assertEquals( msg + " .name", expected.name, actual.name );
    Assert.assertEquals( msg + " .value", expected.value, actual.value );
  }

  @Test
  public void testUnmarshal() throws Exception {
    JobParamsAdapter adapter = new JobParamsAdapter();

    Map<String, Object> expectedDataMap = new HashMap<>();
    expectedDataMap.put( "a", "A" );
    expectedDataMap.put( "bb", "[B]" );
    expectedDataMap.put( "ccc", "[C].[CCC]" );
    expectedDataMap.put( "dddd", "[D].[DDD,ddd]" );
    JobParams dataJobParams = createJobParams( new JobParam[]{
      createJobParam( "a", "A" ),
      createJobParam( "bb", "[B]" ),
      createJobParam( "ccc", "[C].[CCC]" ),
      createJobParam( "dddd", "[D].[DDD,ddd]" )
    } );

    Map<String, Object> resultMap = adapter.unmarshal( dataJobParams );

    Assert.assertNotNull( "resultMap", resultMap );
    Assert.assertEquals( "resultMap.size", expectedDataMap.size(), resultMap.size() );
    for ( String key : expectedDataMap.keySet() ) {
      assertEquals( "resultMap[" + key + "]", expectedDataMap.get( key ), resultMap.get( key ) );
    }
  }

  @Test
  public void testUnmarshalMultiValue() throws Exception {
    JobParamsAdapter adapter = new JobParamsAdapter();

    Map<String, Object> expectedDataMap = new HashMap<>();
    expectedDataMap.put( "a", "A" );
    expectedDataMap.put( "bb", "[B]" );
    final List<String> cValue = Arrays.asList( "[C].[CCC]", "[D].[DDD,ddd]" );
    expectedDataMap.put( "ccc", cValue );
    JobParams dataJobParams = createJobParams( new JobParam[]{
      createJobParam( "a", "A" ),
      createJobParam( "bb", "[B]" ),
      createJobParam( "ccc", "[C].[CCC]" ),
      createJobParam( "ccc", "[D].[DDD,ddd]" )
    } );

    Map<String, Object> resultMap = adapter.unmarshal( dataJobParams );

    Assert.assertNotNull( "resultMap", resultMap );
    Assert.assertEquals( "resultMap.size", expectedDataMap.size(), resultMap.size() );
    for ( String key : new String[] { "a", "bb" } ) {
      assertEquals( "resultMap[" + key + "]", expectedDataMap.get( key ), resultMap.get( key ) );
    }

    String key = "ccc";
    assertTrue( "resultMap[" + key + "] is collection", resultMap.get( key ) instanceof Collection );
    Collection<?> actualCValue = (Collection<?>) resultMap.get( key );
    assertEquals( "resultMap[" + key + "].size", cValue.size(), actualCValue.size() );
    assertTrue( "resultMap[" + key + "] all expected values", cValue.containsAll( actualCValue ) );

  }

  @Test
  public void testMarshalRootLevelTakesPriorityOverVariables() throws Exception {
    JobParamsAdapter adapter = new JobParamsAdapter();

    Map<String, Object> dataMap = new HashMap<>();
    // Root-level value — should win over the "" in variables
    dataMap.put( "project", "myValue" );
    dataMap.put( "otherParam", "otherValue" );

    // Variables manifest — "project" has "" (manifest entry), "onlyInVars" is unique to variables
    HashMap<String, String> variables = new HashMap<>();
    variables.put( "project", "" );
    variables.put( "onlyInVars", "varsValue" );
    dataMap.put( "variables", variables );

    // Parameters map — "project" also here, but root-level should still win
    HashMap<String, String> parameters = new HashMap<>();
    parameters.put( "project", "paramLevel" );
    parameters.put( "paramOnly", "paramValue" );
    dataMap.put( "parameters", parameters );

    JobParams expectedJobParams = createJobParams( new JobParam[]{
      createJobParam( "onlyInVars", "varsValue" ),
      createJobParam( "otherParam", "otherValue" ),
      createJobParam( "paramOnly", "paramValue" ),
      createJobParam( "project", "myValue" )
    } );

    final JobParams resultJobParams = adapter.marshal( dataMap );

    assertNotNull( resultJobParams );
    assertNotNull( resultJobParams.jobParams );
    Arrays.sort( resultJobParams.jobParams, new JobParamWholeComparator() );
    assertJobParamArrayEquals( "", expectedJobParams.jobParams, resultJobParams.jobParams );
  }

  @Test
  public void testMarshalParametersTakePriorityOverVariables() throws Exception {
    JobParamsAdapter adapter = new JobParamsAdapter();

    Map<String, Object> dataMap = new HashMap<>();

    HashMap<String, String> variables = new HashMap<>();
    variables.put( "shared", "varValue" );
    variables.put( "onlyVar", "onlyVarValue" );
    dataMap.put( "variables", variables );

    HashMap<String, String> parameters = new HashMap<>();
    parameters.put( "shared", "paramValue" );
    parameters.put( "onlyParam", "onlyParamValue" );
    dataMap.put( "parameters", parameters );

    JobParams expectedJobParams = createJobParams( new JobParam[]{
      createJobParam( "onlyParam", "onlyParamValue" ),
      createJobParam( "onlyVar", "onlyVarValue" ),
      createJobParam( "shared", "paramValue" )
    } );

    final JobParams resultJobParams = adapter.marshal( dataMap );

    assertNotNull( resultJobParams );
    assertNotNull( resultJobParams.jobParams );
    Arrays.sort( resultJobParams.jobParams, new JobParamWholeComparator() );
    assertJobParamArrayEquals( "", expectedJobParams.jobParams, resultJobParams.jobParams );
  }

  @Test
  public void testMarshalPreservesUnknownRootMapEntries() throws Exception {
    JobParamsAdapter adapter = new JobParamsAdapter();

    Map<String, Object> dataMap = new HashMap<>();
    HashMap<String, String> customMap = new HashMap<>();
    customMap.put( "custom1", "value1" );
    customMap.put( "custom2", "value2" );
    dataMap.put( "customMap", customMap );

    HashMap<String, String> variables = new HashMap<>();
    variables.put( "variableOnly", "variableValue" );
    dataMap.put( "variables", variables );

    JobParams expectedJobParams = createJobParams( new JobParam[]{
      createJobParam( "custom1", "value1" ),
      createJobParam( "custom2", "value2" ),
      createJobParam( "variableOnly", "variableValue" )
    } );

    final JobParams resultJobParams = adapter.marshal( dataMap );

    assertNotNull( resultJobParams );
    assertNotNull( resultJobParams.jobParams );
    Arrays.sort( resultJobParams.jobParams, new JobParamWholeComparator() );
    assertJobParamArrayEquals( "", expectedJobParams.jobParams, resultJobParams.jobParams );
  }

  JobParam createJobParam( String n, String v ) {
    JobParam r = new JobParam();
    r.name = n;
    r.value = v;
    return r;
  }

  JobParams createJobParams( JobParam[] v ) {
    JobParams r = new JobParams();
    r.jobParams = v;
    return r;
  }

  static class JobParamWholeComparator implements Comparator<JobParam> {

    @Override
    public int compare( JobParam arg0, JobParam arg1 ) {
      int r = arg0.name.compareTo( arg1.name );
      if ( r != 0 ) {
        return r;
      }
      return arg0.value.compareTo( arg1.value );
    }

  }

}
